package com.togger.ui.logentry

import com.togger.ui.localstorage.LocalStorage
import io.circe.generic.auto._
import io.circe.parser.decode
import io.circe.syntax.EncoderOps

import java.time.LocalDate
import java.util.UUID
import scala.util.Try

/** What an unsaved log entry form holds: its text, its status and the days it is for. */
case class LogEntryDraft(text: String, status: String, dates: List[LocalDate]) {

  /** The draft without the days that can't be used any more; `fallback` when none is left. */
  def keeping(usable: LocalDate => Boolean, fallback: List[LocalDate]): LogEntryDraft = {
    val kept = dates.filter(usable)
    copy(dates = if (kept.isEmpty) fallback else kept)
  }
}

/** An unsaved log entry form in the browser's local storage, so it survives a refresh of the page. One draft for the
  * new entry of a task (no `entryId`) and one for each saved entry that is being changed.
  */
class LogEntryDraftStore(localStorage: LocalStorage, accountId: UUID, taskId: UUID, entryId: Option[UUID]) {

  import LogEntryDraftStore._

  private val key = s"$KeyPrefix$accountId-$taskId${entryId.fold("")(value => s"-$value")}"

  /** The stored draft, unless there is none or it was written by a version that can't be read any more. */
  def load(): Option[LogEntryDraft] =
    Try(localStorage.getItem(key)).toOption.flatten
      .flatMap(stored => decode[Envelope](stored).toOption)
      .filter(_.version == Version)
      .map(_.draft)

  /** A form that is as saved has nothing to keep, so its draft is removed. */
  def save(draft: LogEntryDraft, saved: LogEntryDraft): Unit =
    if (draft == saved) clear()
    else Try(localStorage.setItem(key, Envelope(Version, draft).asJson.noSpaces)): Unit

  def clear(): Unit = Try(localStorage.removeItem(key)): Unit
}

object LogEntryDraftStore {

  val KeyPrefix = "tg-log-entry-draft-"

  /** Bumped when the stored shape changes in a way old drafts can't be read, which then makes them disappear. */
  val Version = 1

  private case class Envelope(version: Int, draft: LogEntryDraft)
}
