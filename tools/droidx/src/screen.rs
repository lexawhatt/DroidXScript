use crate::State;
use crossterm::{
    cursor::{Hide, MoveTo, Show},
    execute, queue,
    style::{Color, Print, ResetColor, SetForegroundColor},
    terminal::{self, Clear, ClearType, EnterAlternateScreen, LeaveAlternateScreen},
};
use std::io::{self, Write};
use unicode_width::UnicodeWidthChar;

// Treat console entries, project names and ADB responses as untrusted terminal text.
pub fn clean(value: &str, width: usize) -> String {
    let mut cells = 0;
    value
        .chars()
        .map(|c| {
            if c.is_control() || matches!(c, '\u{202a}'..='\u{202e}' | '\u{2066}'..='\u{2069}') {
                ' '
            } else {
                c
            }
        })
        .take_while(|c| {
            cells += c.width().unwrap_or(1);
            cells <= width
        })
        .collect()
}

pub struct Terminal(io::Stdout, Vec<u8>);

impl Terminal {
    pub fn enter() -> io::Result<Self> {
        terminal::enable_raw_mode()?;
        let mut term = Self(io::stdout(), Vec::new());
        execute!(term.0, EnterAlternateScreen, Hide)?;
        Ok(term)
    }

    fn display(&mut self, frame: Vec<u8>) -> io::Result<()> {
        if self.1 != frame {
            self.0.write_all(&frame)?;
            self.0.flush()?;
            self.1 = frame;
        }
        Ok(())
    }

    pub fn render(&mut self, state: &State) -> io::Result<()> {
        let (columns, rows) = terminal::size()?;
        let (width, height) = (columns.saturating_sub(1) as usize, rows as usize);
        let mut out = Vec::new();
        queue!(out, MoveTo(0, 0), Clear(ClearType::All))?;
        let mut line = |y: usize, color, text: &str| -> io::Result<()> {
            if y < height {
                queue!(
                    out,
                    MoveTo(0, y as u16),
                    SetForegroundColor(color),
                    Print(clean(text, width))
                )?;
            }
            Ok(())
        };
        use Color::*;
        if width < 42 || height < 12 {
            line(0, Yellow, "Resize to 43 x 12 or press q")?;
            return self.display(out);
        }
        line(0, Cyan, "DROIDX   /   ADB     ·     Review")?;
        let count = state.devices.len().clamp(1, (height / 5).min(5));
        let start = state.index.saturating_sub(count - 1);
        if state.devices.is_empty() {
            line(1, Yellow, "  Waiting for an ADB device…")?;
        }
        for (i, d) in state.devices.iter().skip(start).take(count).enumerate() {
            let (marker, color) = if i + start == state.index {
                ("›", Green)
            } else {
                (" ", DarkGrey)
            };
            line(
                i + 1,
                color,
                &format!("{marker} {}  {}  {}", d.serial, d.state, d.model),
            )?;
        }
        let snap = &state.snapshot;
        let message = if state.selected().is_some_and(|d| !d.online()) {
            "Check the USB cable and approve debugging on the phone."
        } else if snap.message.is_empty() {
            "Open Review with o, then press l to link."
        } else {
            &snap.message
        };
        line(count + 2, Yellow, message)?;
        if let Some(project) = &snap.project {
            line(
                count + 3,
                White,
                &format!(
                    "{}   {} / {}",
                    snap.status.as_deref().unwrap_or(""),
                    project,
                    snap.file.as_deref().unwrap_or("")
                ),
            )?;
        }
        let top = count + 5;
        let limit = height - 3 - top;
        let logs: Vec<_> = snap
            .logs
            .iter()
            .filter(|s| !state.errors_only || s.starts_with("[ERROR]"))
            .collect();
        let end = logs
            .len()
            .saturating_sub(state.offset)
            .max(limit.min(logs.len()));
        let begin = end.saturating_sub(limit);
        let mode = if state.errors_only {
            "ERRORS"
        } else {
            "CONSOLE"
        };
        line(
            top - 1,
            Cyan,
            &format!(
                "{mode}   {end} / {}   {}   +{}",
                logs.len(),
                if end == logs.len() { "LIVE" } else { "HISTORY" },
                state.horizontal
            ),
        )?;
        for (i, text) in logs[begin..end].iter().enumerate() {
            let color = if text.starts_with("[ERROR]") {
                Red
            } else if text.starts_with("[WARN]") {
                Yellow
            } else {
                Grey
            };
            let visible: String = text.chars().skip(state.horizontal).collect();
            line(top + i, color, &visible)?;
        }
        line(height - 3, Cyan, "↑↓ device   o open   l link   u unlink")?;
        line(height - 2, Cyan, "r run   s stop   e errors   q quit")?;
        line(height - 1, Grey, "k/j scroll   ←→ pan   f follow")?;
        self.display(out)
    }
}

impl Drop for Terminal {
    fn drop(&mut self) {
        let _ = execute!(self.0, ResetColor, Show, LeaveAlternateScreen);
        let _ = terminal::disable_raw_mode();
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn plain_text_and_cell_width() {
        assert_eq!(clean("123中", 4), "123");
        assert_eq!(clean("ok\n\x1b[2J\r\u{202e}", 80), "ok  [2J  ");
        assert_eq!(clean("電池", 4), "電池");
    }
}
