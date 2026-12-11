package com.togger.ui.task

import com.togger.ui.localstorage.LocalStorage
import io.circe.generic.auto._
import io.circe.parser.decode
import io.circe.syntax.EncoderOps

import java.util.UUID
import scala.util.Try

/** The description text of an unfinished task form in the browser's local storage, so it survives closing the form, a
  * refresh or a crash. `scope` tells the forms apart (create, edit, quick), `id` is the project or task the text is
  * for.
  */
class TaskDescriptionDraftStore(localStorage: LocalStorage, accountId: UUID, scope: String, id: Option[UUID]) {

  import TaskDescriptionDraftStore._

  private val key = s"$KeyPrefix$scope-$accountId${id.fold("")(value => s"-$value")}"

  /** The saved text, unless there is none, it is blank, or it was written by a version that can't be read any more. */
  def load(): Option[String] =
    Try(localStorage.getItem(key)).toOption.flatten
      .flatMap(stored => decode[Envelope](stored).toOption)
      .filter(_.version == Version)
      .map(_.text)
      .filter(_.trim.nonEmpty)

  /** Saving a blank text removes the draft, so there is never a stored draft with nothing in it. */
  def save(text: String): Unit =
    if (text.trim.isEmpty) clear()
    else Try(localStorage.setItem(key, Envelope(Version, text).asJson.noSpaces)): Unit

  def clear(): Unit = Try(localStorage.removeItem(key)): Unit
}

object TaskDescriptionDraftStore {

  val KeyPrefix = "tg-task-description-draft-"

  val CreateScope = "create"
  val EditScope = "edit"
  val QuickScope = "quick"

  /** A stored text is only worth offering when it differs from what the task has now. */
  def offered(draft: Option[String], saved: String): Option[String] = draft.filter(_ != saved)

  val ExcerptLines = 3

  /** The first lines of a draft and how many more there are, for the short look at it before it is restored. */
  def excerpt(draft: String, maxLines: Int = ExcerptLines): (Seq[String], Int) = {
    val lines = draft.linesIterator.toSeq
    (lines.take(maxLines), (lines.size - maxLines).max(0))
  }

  /** Bumped when the stored shape changes in a way old drafts can't be read, which then makes them disappear. */
  val Version = 1

  private case class Envelope(version: Int, text: String)
}
