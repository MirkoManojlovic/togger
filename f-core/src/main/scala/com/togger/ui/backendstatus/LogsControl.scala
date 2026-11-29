package com.togger.ui.backendstatus

import scala.concurrent.Future
import scala.scalajs.concurrent.JSExecutionContext.Implicits.queue
import scala.scalajs.js

/** The log files of `~/togger/logs`, provided by the Tauri app (`window.tgLogs` in main.js, read by Rust so it works
  * while the backend is down). Not there in a browser or in the frontend preview.
  */
class LogsControl {

  private val bridge: Option[js.Dynamic] =
    Option(js.Dynamic.global.window.tgLogs).filterNot(js.isUndefined).map(_.asInstanceOf[js.Dynamic])

  val isAvailable: Boolean = bridge.isDefined

  def list(): Future[List[LogFileEntry]] =
    bridge.fold(Future.successful(List.empty[LogFileEntry])) { bridge =>
      bridge
        .list()
        .asInstanceOf[js.Promise[js.Array[js.Dynamic]]]
        .toFuture
        .map(_.toList.flatMap(LogFilesModel.parseEntry))
    }

  def read(name: String, maxLines: Int): Future[LogContent] =
    bridge.fold(Future.successful(LogContent(Nil, truncated = false))) { bridge =>
      bridge.read(name, maxLines).asInstanceOf[js.Promise[js.Dynamic]].toFuture.map(LogFilesModel.parseContent)
    }
}
