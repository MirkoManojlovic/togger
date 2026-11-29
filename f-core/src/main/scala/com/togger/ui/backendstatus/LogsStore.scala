package com.togger.ui.backendstatus

import com.raquo.laminar.api.L._
import org.scalajs.dom

import scala.scalajs.concurrent.JSExecutionContext.Implicits.queue

/** The log files and the content of the one the user opened, for the status page. */
class LogsStore(control: LogsControl) {

  private val filesVar = Var[Option[List[LogFileEntry]]](None)
  private val selectedVar = Var[Option[LogFileEntry]](None)
  private val contentVar = Var[Option[LogContent]](None)
  private val errorVar = Var[Option[String]](None)
  private val copiedVar = Var(false)

  val isAvailable: Boolean = control.isAvailable
  val files: Signal[Option[List[LogFileEntry]]] = filesVar.signal
  val selected: Signal[Option[LogFileEntry]] = selectedVar.signal
  val content: Signal[Option[LogContent]] = contentVar.signal
  val error: Signal[Option[String]] = errorVar.signal
  val copied: Signal[Boolean] = copiedVar.signal

  def refreshFiles(): Unit =
    control.list().onComplete {
      case scala.util.Success(files) =>
        errorVar.set(None)
        filesVar.set(Some(files))
        selectedVar.now().filterNot(open => files.exists(_.name == open.name)).foreach(_ => close())
      case scala.util.Failure(e) => fail(e)
    }

  def select(entry: LogFileEntry): Unit =
    if (entry.kind.readable) {
      selectedVar.set(Some(entry))
      contentVar.set(None)
      refreshContent()
    }

  def close(): Unit = {
    copiedVar.set(false)
    selectedVar.set(None)
    contentVar.set(None)
  }

  def refreshContent(): Unit =
    selectedVar.now().foreach { entry =>
      control.read(entry.name, LogsStore.MaxLines).onComplete {
        case scala.util.Success(content) =>
          if (selectedVar.now().exists(_.name == entry.name)) {
            errorVar.set(None)
            contentVar.set(Some(content))
          }
        case scala.util.Failure(e) => fail(e)
      }
    }

  /** Puts the shown lines of the open log on the clipboard; `copied` is true for a moment afterwards. */
  def copyContent(): Unit =
    contentVar.now().foreach { content =>
      dom.window.navigator.clipboard.writeText(LogFilesModel.copyText(content)).toFuture.onComplete {
        case scala.util.Success(_) =>
          copiedVar.set(true)
          val _ = dom.window.setTimeout(() => copiedVar.set(false), LogsStore.CopiedFeedbackMillis.toDouble)
        case scala.util.Failure(e) => fail(e)
      }
    }

  private def fail(e: Throwable): Unit = errorVar.set(Some(Option(e.getMessage).getOrElse(e.toString)))
}

object LogsStore {
  val MaxLines: Int = 500
  val CopiedFeedbackMillis: Int = 2000
}
