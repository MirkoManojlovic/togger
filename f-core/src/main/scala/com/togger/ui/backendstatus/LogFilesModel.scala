package com.togger.ui.backendstatus

import com.togger.ui.task.TgDateFormater

import java.time.LocalDateTime
import scala.scalajs.js

sealed abstract class LogKind(val id: String, val label: String, val readable: Boolean)

object LogKind {
  case object Backend extends LogKind("backend", "Backend", readable = true)
  case object Mcp extends LogKind("mcp", "MCP server", readable = true)
  case object Archive extends LogKind("archive", "Archive", readable = false)

  val all: List[LogKind] = List(Backend, Mcp, Archive)

  def fromId(id: String): Option[LogKind] = all.find(_.id == id)
}

/** A file of `~/togger/logs`; `startedAt` is the local time from its name. */
case class LogFileEntry(name: String, kind: LogKind, startedAt: LocalDateTime, sizeBytes: Long)

/** The last lines of a log; `truncated` when the file has earlier lines. */
case class LogContent(lines: List[String], truncated: Boolean)

sealed abstract class LogLevel(val id: String)

object LogLevel {
  case object Trace extends LogLevel("TRACE")
  case object Debug extends LogLevel("DEBUG")
  case object Info extends LogLevel("INFO")
  case object Warn extends LogLevel("WARN")
  case object Error extends LogLevel("ERROR")
  case object Fatal extends LogLevel("FATAL")

  val all: List[LogLevel] = List(Trace, Debug, Info, Warn, Error, Fatal)

  def fromId(id: String): Option[LogLevel] = all.find(_.id == id)
}

/** A log line with the indented message lines that follow it. `header` is empty for lines that belong to an entry whose
  * start is cut off.
  */
case class LogEntryView(header: Option[String], level: Option[LogLevel], body: List[String])

object LogFilesModel {

  private val HeaderLine =
    """^\d{4}\.\d{2}\.\d{2} \d{2}:\d{2}:\d{2}:\d{3} .*?\b(TRACE|DEBUG|INFO|WARN|ERROR|FATAL)\b.*$""".r

  def startedText(entry: LogFileEntry, formater: TgDateFormater): String =
    formater.asAmericanDateTime(entry.startedAt)

  def sizeText(bytes: Long): String =
    if (bytes < 1024) s"$bytes B"
    else if (bytes < 1024L * 1024) f"${bytes / 1024.0}%.1f KB"
    else f"${bytes / (1024.0 * 1024)}%.1f MB"

  def parseEntry(raw: js.Dynamic): Option[LogFileEntry] =
    for {
      kind <- LogKind.fromId(raw.kind.asInstanceOf[String])
      startedAt <- scala.util.Try(LocalDateTime.parse(raw.startedAt.asInstanceOf[String])).toOption
    } yield LogFileEntry(raw.name.asInstanceOf[String], kind, startedAt, raw.sizeBytes.asInstanceOf[Double].toLong)

  def parseContent(raw: js.Dynamic): LogContent =
    LogContent(raw.lines.asInstanceOf[js.Array[String]].toList, raw.truncated.asInstanceOf[Boolean])

  def copyText(content: LogContent): String = content.lines.mkString("\n")

  /** Groups every log line with the message lines after it. */
  def groupLines(lines: List[String]): List[LogEntryView] =
    lines
      .foldLeft(List.empty[LogEntryView]) { (entries, line) =>
        line match {
          case HeaderLine(level) => LogEntryView(Some(line), LogLevel.fromId(level), Nil) :: entries
          case _ =>
            entries match {
              case last :: rest => last.copy(body = last.body :+ line) :: rest
              case Nil          => List(LogEntryView(None, None, List(line)))
            }
        }
      }
      .reverse
}
