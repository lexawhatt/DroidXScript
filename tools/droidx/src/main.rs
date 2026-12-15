#![forbid(unsafe_code)]

mod adb;
mod screen;

use adb::{Action, Device, Snapshot};
use crossterm::event::{self, Event, KeyCode as Key, KeyEventKind, KeyModifiers};
use std::{
    hash::{BuildHasher, RandomState},
    io::{self, IsTerminal},
    sync::mpsc,
    thread,
    time::{Duration, Instant},
};

enum Work {
    Devices,
    Open(String),
    Command(String, Action),
}

enum Update {
    Devices(io::Result<Vec<Device>>),
    Response(String, io::Result<Snapshot>),
}

fn worker(work: mpsc::Receiver<Work>, updates: mpsc::Sender<Update>) {
    let session = RandomState::new().hash_one(std::process::id());
    for request in work {
        let result = match request {
            Work::Devices => Update::Devices(adb::devices()),
            Work::Open(id) => {
                let reply = adb::open(&id).map(|()| Snapshot {
                    message: "DroidXScript opened. Press L to link the console.".into(),
                    ..Snapshot::default()
                });
                Update::Response(id, reply)
            }
            Work::Command(id, action) => {
                let reply = adb::request(&id, session, action);
                Update::Response(id, reply)
            }
        };
        if updates.send(result).is_err() {
            break;
        }
    }
}

#[derive(Default)]
struct State {
    devices: Vec<Device>,
    index: usize,
    snapshot: Snapshot,
    offset: usize,
    errors_only: bool,
    waiting: usize,
    horizontal: usize,
}

impl State {
    fn selected(&self) -> Option<&Device> {
        self.devices.get(self.index)
    }

    fn linked(&self) -> bool {
        self.snapshot.project.is_some() || self.snapshot.pending
    }

    fn update(&mut self, event: Update) {
        match event {
            Update::Devices(result) => {
                let previous = self.selected().cloned();
                self.devices = match result {
                    Ok(list) => list,
                    Err(e) => {
                        self.snapshot = Snapshot {
                            message: e.to_string(),
                            ..Snapshot::default()
                        };
                        self.devices.clear();
                        self.index = 0;
                        return;
                    }
                };
                self.index = self
                    .devices
                    .iter()
                    .position(|d| Some(&d.serial) == previous.as_ref().map(|p| &p.serial))
                    .unwrap_or(0);
                if previous.as_ref() != self.selected() {
                    self.snapshot = Snapshot::default();
                    self.offset = 0;
                    self.horizontal = 0;
                }
            }
            Update::Response(id, result) => {
                self.waiting = self.waiting.saturating_sub(1);
                if self
                    .selected()
                    .is_some_and(|d| d.online() && d.serial == id)
                {
                    self.snapshot = result.unwrap_or_else(|e| Snapshot {
                        message: e.to_string(),
                        ..Snapshot::default()
                    });
                    if !self.linked() {
                        self.offset = 0;
                        self.horizontal = 0;
                    }
                }
            }
        }
    }

    fn send(&mut self, tx: &mpsc::Sender<Work>, action: Option<Action>) {
        let Some(device) = self.selected().filter(|d| d.online()) else {
            return;
        };
        let id = device.serial.clone();
        let request = match action {
            None => Work::Open(id),
            Some(action) => Work::Command(id, action),
        };
        if self.waiting < 2 && tx.send(request).is_ok() {
            self.waiting += 1;
        }
    }

    fn change_device(&mut self, tx: &mpsc::Sender<Work>, next: usize) {
        if next >= self.devices.len() || self.index == next {
            return;
        }
        if self.linked() {
            self.send(tx, Some(Action::Unlink));
        }
        self.snapshot = Snapshot::default();
        self.offset = 0;
        self.horizontal = 0;
        self.index = next;
    }
}

fn tui() -> io::Result<()> {
    if !io::stdin().is_terminal() || !io::stdout().is_terminal() {
        return Err(io::Error::other(
            "Use a terminal for the TUI or run droidx devices",
        ));
    }
    let (tx, work) = mpsc::channel();
    let (updates, rx) = mpsc::channel();
    let worker = thread::spawn(move || worker(work, updates));
    let mut state = State::default();
    let mut screen = screen::Terminal::enter()?;
    // A disconnected PTY can leave the event reader blocked even with a poll timeout.
    // Keep the UI responsible for detecting hangup and ending the ADB session.
    let (keys, input) = mpsc::sync_channel(16);
    thread::spawn(move || {
        while let Ok(event) = event::read() {
            if keys.send(event).is_err() {
                break;
            }
        }
    });
    let mut next = Instant::now();
    let mut dirty = true;
    let mut scanning = false;
    while io::stdin().is_terminal() && io::stdout().is_terminal() {
        for update in rx.try_iter() {
            if matches!(update, Update::Devices(_)) {
                scanning = false;
            }
            state.update(update);
            dirty = true;
        }
        if Instant::now() >= next {
            if state.waiting == 0 && !scanning {
                scanning = true;
                tx.send(Work::Devices)
                    .map_err(|_| io::Error::other("ADB worker stopped"))?;
                if state.linked() {
                    state.send(&tx, Some(Action::Status));
                }
            }
            next = Instant::now() + Duration::from_secs(1);
        }
        if dirty {
            screen.render(&state)?;
            dirty = false;
        }
        let event = match input.recv_timeout(Duration::from_millis(80)) {
            Ok(event) => event,
            Err(mpsc::RecvTimeoutError::Timeout) => continue,
            Err(mpsc::RecvTimeoutError::Disconnected) => break,
        };
        dirty = true;
        let Event::Key(key) = event else {
            continue;
        };
        if key.kind != KeyEventKind::Press {
            continue;
        }
        if key.code == Key::Char('c') && key.modifiers.contains(KeyModifiers::CONTROL) {
            break;
        }
        let code = match key.code {
            Key::Char(c) => Key::Char(c.to_ascii_lowercase()),
            other => other,
        };
        match code {
            Key::Esc | Key::Char('q') => break,
            Key::Up => state.change_device(&tx, state.index.saturating_sub(1)),
            Key::Down => state.change_device(&tx, state.index + 1),
            Key::Left => state.horizontal = state.horizontal.saturating_sub(16),
            Key::Right => state.horizontal = (state.horizontal + 16).min(512),
            Key::Char('o') if !state.linked() => state.send(&tx, None),
            Key::Char('l') => state.send(&tx, Some(Action::Link)),
            Key::Char('u') => state.send(&tx, Some(Action::Unlink)),
            Key::Char('r') if state.snapshot.project.is_some() => {
                state.send(&tx, Some(Action::Run))
            }
            Key::Char('s') if state.snapshot.project.is_some() => {
                state.send(&tx, Some(Action::Stop))
            }
            Key::Char('k') | Key::PageUp => {
                state.offset = (state.offset + 3).min(state.snapshot.logs.len().saturating_sub(1))
            }
            Key::Char('j') | Key::PageDown => state.offset = state.offset.saturating_sub(3),
            Key::Char('e') => {
                state.errors_only = !state.errors_only;
                state.offset = 0;
            }
            Key::End | Key::Char('f') => {
                state.offset = 0;
                state.horizontal = 0;
            }
            _ => {}
        }
    }
    drop(screen);
    if state.linked() || state.waiting > 0 {
        state.send(&tx, Some(Action::Unlink));
    }
    drop(tx);
    let _ = worker.join();
    Ok(())
}

fn main() -> io::Result<()> {
    match std::env::args().nth(1).as_deref() {
        Some("tui") => tui(),
        Some("devices") => {
            for device in adb::devices()? {
                println!(
                    "{}",
                    screen::clean(
                        &format!("{}  {}  {}", device.serial, device.state, device.model),
                        160
                    )
                );
            }
            Ok(())
        }
        _ => {
            println!("Usage: droidx tui | devices");
            Ok(())
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    fn device(id: &str) -> Device {
        Device {
            serial: id.into(),
            state: "device".into(),
            model: String::new(),
        }
    }

    #[test]
    fn refresh_retains_serial_and_clears_disconnected_output() {
        let mut state = State::default();
        state.update(Update::Devices(Ok(vec![device("a"), device("b")])));
        state.update(Update::Response(
            "a".into(),
            Ok(Snapshot {
                project: Some("A".into()),
                ..Snapshot::default()
            }),
        ));
        state.update(Update::Devices(Ok(vec![device("b"), device("a")])));
        assert_eq!(state.index, 1);
        assert!(state.linked());
        state.update(Update::Devices(Ok(vec![device("b")])));
        state.update(Update::Response(
            "a".into(),
            Ok(Snapshot {
                project: Some("A".into()),
                ..Snapshot::default()
            }),
        ));
        assert!(!state.linked());
        assert_eq!(state.index, 0);
    }
}
