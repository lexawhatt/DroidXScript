use serde::Deserialize;
use std::{
    io::{self, Read, Write},
    process::{Command, Stdio},
    thread,
    time::Duration,
};
use wait_timeout::ChildExt;

#[derive(Clone, Debug, PartialEq, Eq)]
pub struct Device {
    pub serial: String,
    pub state: String,
    pub model: String,
}

impl Device {
    pub fn online(&self) -> bool {
        self.state == "device"
    }
}

#[derive(Debug, Default, Deserialize)]
pub struct Snapshot {
    pub message: String,
    pub project: Option<String>,
    pub file: Option<String>,
    pub status: Option<String>,
    pub logs: Vec<String>,
    #[serde(default)]
    pub pending: bool,
}

#[derive(Debug, Clone, Copy, Eq, PartialEq)]
pub enum Action {
    Status,
    Link,
    Unlink,
    Run,
    Stop,
}

fn parse_devices(output: &str) -> Vec<Device> {
    output
        .lines()
        .skip_while(|line| !line.starts_with("List of devices attached"))
        .skip(1)
        .filter_map(|line| {
            let mut fields = line.split_whitespace();
            let serial = fields.next()?.to_string();
            let state = fields.next()?.to_string();
            let model = fields
                .find_map(|s| s.strip_prefix("model:"))
                .unwrap_or("")
                .replace('_', " ");
            Some(Device {
                serial,
                state,
                model,
            })
        })
        .collect()
}

fn adb(args: &[&str], input: &str) -> io::Result<String> {
    let mut child = Command::new("adb")
        .args(args)
        .stdin(Stdio::piped())
        .stdout(Stdio::piped())
        .stderr(Stdio::piped())
        .spawn()
        .map_err(|e| io::Error::new(e.kind(), format!("Starting adb failed. Check PATH. {e}")))?;
    let stdout = child.stdout.take().unwrap();
    let stderr = child.stderr.take().unwrap();
    // Drain both pipes while waiting. A full log buffer must never block the timeout.
    fn drain(pipe: impl Read + Send + 'static) -> thread::JoinHandle<io::Result<String>> {
        thread::spawn(move || {
            let mut bytes = Vec::new();
            pipe.take(512 * 1024).read_to_end(&mut bytes)?;
            Ok(String::from_utf8_lossy(&bytes).into_owned())
        })
    }
    let out = drain(stdout);
    let err = drain(stderr);
    let write = child.stdin.take().unwrap().write_all(input.as_bytes());
    let status = match child.wait_timeout(Duration::from_secs(4)) {
        Ok(Some(status)) => status,
        result => {
            let _ = child.kill();
            let _ = child.wait();
            return Err(result
                .err()
                .unwrap_or_else(|| io::Error::new(io::ErrorKind::TimedOut, "ADB timed out")));
        }
    };
    let read = |reader: thread::JoinHandle<io::Result<String>>| {
        reader
            .join()
            .map_err(|_| io::Error::other("ADB pipe failed"))?
    };
    let stdout = read(out)?;
    let stderr = read(err)?;
    if !status.success() {
        let reason = if stderr.trim().is_empty() {
            &stdout
        } else {
            &stderr
        };
        return Err(io::Error::other(reason.trim().to_owned()));
    }
    write?;
    Ok(stdout)
}

pub fn devices() -> io::Result<Vec<Device>> {
    adb(&["devices", "-l"], "").map(|s| parse_devices(&s))
}

pub fn open(serial: &str) -> io::Result<()> {
    let out = adb(
        &[
            "-s",
            serial,
            "shell",
            "am",
            "start",
            "-n",
            "uz.droidxscript.review/uz.droidxscript.MainActivity",
        ],
        "",
    )?;
    if out.contains("Error") {
        return Err(io::Error::other("Install DroidXScript Review first"));
    }
    Ok(())
}

fn script(session: u64, action: Action) -> String {
    let verb = match action {
        Action::Status => "status",
        Action::Link => "link",
        Action::Unlink => "unlink",
        Action::Run => "run",
        Action::Stop => "stop",
    };
    // Only the fixed verb and a hex identifier enter the script. The device serial
    // is passed directly to adb. Project names, source and console data never enter sh.
    format!(
        r#"cd cache || exit 1
p=dx-{session:016x}-$$-{verb}
trap 'rm -f "$p" "$p.json"' EXIT
: > "$p" || exit 1
i=0
while [ "$i" -lt 30 ]; do
  if [ -f "$p.json" ]; then cat "$p.json"; exit $?; fi
  sleep 0.05
  i=$((i+1))
done
echo "Open the current Review build in the foreground and try L again" >&2
exit 1
"#
    )
}

pub fn request(serial: &str, session: u64, action: Action) -> io::Result<Snapshot> {
    let json = adb(
        &[
            "-s",
            serial,
            "shell",
            "-T",
            "run-as",
            "uz.droidxscript.review",
            "sh",
        ],
        &script(session, action),
    )?;
    serde_json::from_str(&json).map_err(|e| {
        io::Error::new(
            io::ErrorKind::InvalidData,
            format!("Invalid Review reply. {e}"),
        )
    })
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn separates_authorized_and_offline_devices() {
        let rows = parse_devices("* daemon started successfully *\nList of devices attached\nabc device product:test model:Phone_X transport_id:1\n10.0.0.1:5555 offline\nxyz unauthorized\n\n");
        assert_eq!(rows.len(), 3);
        assert!(rows[0].online());
        assert_eq!(rows[0].model, "Phone X");
        assert_eq!(rows[1].serial, "10.0.0.1:5555");
        assert!(!rows[1].online());
        assert!(!rows[2].online());
    }

    #[test]
    fn restricted_request_protocol() {
        assert!(script(17, Action::Run).contains("dx-0000000000000011-$$-run"));
        let response: Snapshot =
            serde_json::from_str(r#"{"message":"Confirm","logs":[]}"#).unwrap();
        assert!(response.project.is_none());
    }
}
