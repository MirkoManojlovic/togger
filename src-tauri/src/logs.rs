//! Lists the log files the sidecar wrapper scripts and the backend write to `~/togger/logs`.

use serde::Serialize;
use std::fs::File;
use std::io::{Read, Seek, SeekFrom};
use std::path::{Path, PathBuf};

const BACKEND_SUFFIX: &str = "-togger-log.txt";
const MCP_SUFFIX: &str = "-togger-mcp-log.txt";
const ARCHIVE_PREFIX: &str = "archived_logs_";
const ARCHIVE_SUFFIX: &str = ".zip";
const DEFAULT_MAX_LINES: usize = 500;
const MAX_LINES_LIMIT: usize = 5000;
const CHUNK_BYTES: u64 = 64 * 1024;

#[derive(Serialize, Debug, Clone, Copy, PartialEq, Eq)]
#[serde(rename_all = "lowercase")]
pub enum LogKind {
    Backend,
    Mcp,
    Archive,
}

#[derive(Serialize, Debug, Clone, PartialEq, Eq)]
#[serde(rename_all = "camelCase")]
pub struct LogFile {
    pub name: String,
    pub kind: LogKind,
    /// Local date-time from the file name, `yyyy-MM-ddTHH:mm:ss` (no zone); for archives the day at midnight.
    pub started_at: String,
    pub size_bytes: u64,
}

pub fn logs_dir() -> Option<PathBuf> {
    let home = std::env::var_os("HOME").or_else(|| std::env::var_os("USERPROFILE"))?;
    Some(PathBuf::from(home).join("togger").join("logs"))
}

/// Kind and local start time of a log file name; `None` for any other name.
pub fn parse_name(name: &str) -> Option<(LogKind, String)> {
    if let Some(stamp) = name.strip_suffix(MCP_SUFFIX) {
        return parse_stamp(stamp).map(|t| (LogKind::Mcp, t));
    }
    if let Some(stamp) = name.strip_suffix(BACKEND_SUFFIX) {
        return parse_stamp(stamp).map(|t| (LogKind::Backend, t));
    }
    let day = name
        .strip_prefix(ARCHIVE_PREFIX)?
        .strip_suffix(ARCHIVE_SUFFIX)?;
    parse_day(day).map(|t| (LogKind::Archive, t))
}

/// `yyyyMMddHHmmss` -> `yyyy-MM-ddTHH:mm:ss`.
fn parse_stamp(stamp: &str) -> Option<String> {
    if stamp.len() != 14 || !stamp.bytes().all(|b| b.is_ascii_digit()) {
        return None;
    }
    let (year, month, day) = (&stamp[0..4], num(&stamp[4..6])?, num(&stamp[6..8])?);
    let (hour, minute, second) = (
        num(&stamp[8..10])?,
        num(&stamp[10..12])?,
        num(&stamp[12..14])?,
    );
    if !(1..=12).contains(&month)
        || !(1..=31).contains(&day)
        || hour > 23
        || minute > 59
        || second > 59
    {
        return None;
    }
    Some(format!(
        "{year}-{month:02}-{day:02}T{hour:02}:{minute:02}:{second:02}"
    ))
}

/// `yyyyMMdd` -> `yyyy-MM-ddT00:00:00`.
fn parse_day(day: &str) -> Option<String> {
    parse_stamp(&format!("{day}000000"))
}

fn num(s: &str) -> Option<u32> {
    s.parse().ok()
}

/// Log files of `dir`, newest first; a missing directory gives an empty list.
pub fn list_in(dir: &Path) -> Vec<LogFile> {
    let Ok(entries) = std::fs::read_dir(dir) else {
        return Vec::new();
    };
    let mut files: Vec<LogFile> = entries
        .filter_map(Result::ok)
        .filter_map(|entry| {
            let metadata = entry.metadata().ok().filter(|m| m.is_file())?;
            let name = entry.file_name().into_string().ok()?;
            let (kind, started_at) = parse_name(&name)?;
            Some(LogFile {
                name,
                kind,
                started_at,
                size_bytes: metadata.len(),
            })
        })
        .collect();
    files.sort_by(|a, b| {
        b.started_at
            .cmp(&a.started_at)
            .then_with(|| a.name.cmp(&b.name))
    });
    files
}

#[tauri::command]
pub fn logs_list() -> Vec<LogFile> {
    logs_dir().map(|dir| list_in(&dir)).unwrap_or_default()
}

#[derive(Serialize, Debug, Clone, PartialEq, Eq)]
#[serde(rename_all = "camelCase")]
pub struct LogContent {
    pub lines: Vec<String>,
    /// True when the file has earlier lines that are not part of `lines`.
    pub truncated: bool,
}

/// Last `max_lines` lines of the readable log `name` in `dir`. Only backend and MCP log files can be read:
/// the name must parse as one, which also rules out path separators and `..`.
pub fn read_tail_in(dir: &Path, name: &str, max_lines: usize) -> Result<LogContent, String> {
    match parse_name(name) {
        Some((LogKind::Backend | LogKind::Mcp, _)) => {}
        _ => return Err(format!("Not a readable log file: {name}")),
    }
    let max_lines = max_lines.clamp(1, MAX_LINES_LIMIT);
    let mut file = File::open(dir.join(name)).map_err(|e| format!("Cannot open {name}: {e}"))?;
    let len = file.metadata().map_err(|e| e.to_string())?.len();

    let mut pos = len;
    let mut bytes: Vec<u8> = Vec::new();
    // max_lines + 2 newlines: a trailing one, max_lines complete lines and the end of a possibly cut first line.
    while pos > 0 && bytes.iter().filter(|b| **b == b'\n').count() < max_lines + 2 {
        let step = pos.min(CHUNK_BYTES);
        pos -= step;
        file.seek(SeekFrom::Start(pos)).map_err(|e| e.to_string())?;
        let mut chunk = vec![0u8; step as usize];
        file.read_exact(&mut chunk).map_err(|e| e.to_string())?;
        chunk.extend_from_slice(&bytes);
        bytes = chunk;
    }

    let text = String::from_utf8_lossy(&bytes);
    let mut lines: Vec<&str> = text.lines().collect();
    let cut_at_start = pos > 0;
    if cut_at_start && !lines.is_empty() {
        lines.remove(0);
    }
    let truncated = cut_at_start || lines.len() > max_lines;
    let skip = lines.len().saturating_sub(max_lines);
    Ok(LogContent {
        lines: lines[skip..].iter().map(|l| l.to_string()).collect(),
        truncated,
    })
}

#[tauri::command]
pub fn logs_read(name: String, max_lines: Option<usize>) -> Result<LogContent, String> {
    let dir = logs_dir().ok_or_else(|| "Home directory not found".to_string())?;
    read_tail_in(&dir, &name, max_lines.unwrap_or(DEFAULT_MAX_LINES))
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn parses_backend_name() {
        assert_eq!(
            parse_name("20261129164951-togger-log.txt"),
            Some((LogKind::Backend, "2026-11-29T16:49:51".to_string()))
        );
    }

    #[test]
    fn parses_mcp_name() {
        assert_eq!(
            parse_name("20261129164951-togger-mcp-log.txt"),
            Some((LogKind::Mcp, "2026-11-29T16:49:51".to_string()))
        );
    }

    #[test]
    fn parses_archive_name() {
        assert_eq!(
            parse_name("archived_logs_20261129.zip"),
            Some((LogKind::Archive, "2026-11-29T00:00:00".to_string()))
        );
    }

    #[test]
    fn rejects_other_names() {
        for name in [
            "notes.txt",
            "2026112916495-togger-log.txt",
            "2026112916495x-togger-log.txt",
            "20261329164951-togger-log.txt",
            "20261129256951-togger-log.txt",
            "archived_logs_2026.zip",
            "archived_logs_20261129",
            "20261129164951-togger-log.txt.bak",
        ] {
            assert_eq!(parse_name(name), None, "{name}");
        }
    }

    #[test]
    fn missing_directory_is_empty() {
        assert!(list_in(Path::new("/definitely/not/here")).is_empty());
    }

    #[test]
    fn lists_newest_first_and_skips_unknown_files() {
        let dir = std::env::temp_dir().join(format!("togger-logs-test-{}", std::process::id()));
        let _ = std::fs::remove_dir_all(&dir);
        std::fs::create_dir_all(&dir).unwrap();
        std::fs::write(dir.join("20261128100000-togger-log.txt"), "abc").unwrap();
        std::fs::write(dir.join("20261129164951-togger-log.txt"), "").unwrap();
        std::fs::write(dir.join("20261129164951-togger-mcp-log.txt"), "12").unwrap();
        std::fs::write(dir.join("archived_logs_20261101.zip"), "z").unwrap();
        std::fs::write(dir.join("other.txt"), "x").unwrap();
        std::fs::create_dir(dir.join("20261130000000-togger-log.txt")).unwrap();

        let files = list_in(&dir);
        let _ = std::fs::remove_dir_all(&dir);

        let names: Vec<&str> = files.iter().map(|f| f.name.as_str()).collect();
        assert_eq!(
            names,
            [
                "20261129164951-togger-log.txt",
                "20261129164951-togger-mcp-log.txt",
                "20261128100000-togger-log.txt",
                "archived_logs_20261101.zip"
            ]
        );
        assert_eq!(files[2].size_bytes, 3);
        assert_eq!(files[3].kind, LogKind::Archive);
    }

    fn temp_dir(tag: &str) -> PathBuf {
        let dir = std::env::temp_dir().join(format!("togger-logs-{tag}-{}", std::process::id()));
        let _ = std::fs::remove_dir_all(&dir);
        std::fs::create_dir_all(&dir).unwrap();
        dir
    }

    const LOG: &str = "20261129164951-togger-log.txt";

    #[test]
    fn reads_small_file_completely() {
        let dir = temp_dir("small");
        std::fs::write(dir.join(LOG), "a\n    b\nc\n").unwrap();
        let content = read_tail_in(&dir, LOG, 10).unwrap();
        let _ = std::fs::remove_dir_all(&dir);
        assert_eq!(
            content,
            LogContent {
                lines: vec!["a".into(), "    b".into(), "c".into()],
                truncated: false
            }
        );
    }

    #[test]
    fn reads_only_the_last_lines() {
        let dir = temp_dir("tail");
        let text: String = (1..=20_000).map(|i| format!("line {i}\n")).collect();
        std::fs::write(dir.join(LOG), text).unwrap();
        let content = read_tail_in(&dir, LOG, 3).unwrap();
        let _ = std::fs::remove_dir_all(&dir);
        assert_eq!(content.lines, ["line 19998", "line 19999", "line 20000"]);
        assert!(content.truncated);
    }

    #[test]
    fn file_without_trailing_newline_and_exact_fit() {
        let dir = temp_dir("exact");
        std::fs::write(dir.join(LOG), "a\nb\nc").unwrap();
        let content = read_tail_in(&dir, LOG, 3).unwrap();
        let _ = std::fs::remove_dir_all(&dir);
        assert_eq!(
            content,
            LogContent {
                lines: vec!["a".into(), "b".into(), "c".into()],
                truncated: false
            }
        );
    }

    #[test]
    fn invalid_utf8_is_replaced() {
        let dir = temp_dir("utf8");
        std::fs::write(dir.join(LOG), [b'o', b'k', 0xff, b'\n']).unwrap();
        let content = read_tail_in(&dir, LOG, 5).unwrap();
        let _ = std::fs::remove_dir_all(&dir);
        assert_eq!(content.lines, ["ok\u{fffd}"]);
    }

    #[test]
    fn rejects_unreadable_names() {
        let dir = temp_dir("reject");
        std::fs::write(dir.join("archived_logs_20261129.zip"), "z").unwrap();
        for name in [
            "../secret.txt",
            "archived_logs_20261129.zip",
            "other.txt",
            "/etc/passwd",
            "",
        ] {
            assert!(read_tail_in(&dir, name, 10).is_err(), "{name}");
        }
        assert!(read_tail_in(&dir, LOG, 10).is_err(), "missing file");
        let _ = std::fs::remove_dir_all(&dir);
    }
}
