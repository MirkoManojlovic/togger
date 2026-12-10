package com.togger.ui.desktop

import com.raquo.laminar.api.L._

import scala.concurrent.Future
import scala.scalajs.concurrent.JSExecutionContext.Implicits.queue
import scala.scalajs.js

/** What the Tauri app offers to the page (`window.tgDesktop` in main.js, backed by `settings.rs` and `tray.rs`): the
  * settings that Rust keeps and the "Sync now" of the tray menu. Not there in a browser or in the frontend preview.
  */
object DesktopBridge {

  private val bridge: Option[js.Dynamic] =
    Option(js.Dynamic.global.window.tgDesktop).filterNot(js.isUndefined).map(_.asInstanceOf[js.Dynamic])

  val isAvailable: Boolean = bridge.isDefined

  def closeToTray(): Future[Boolean] =
    bridge.fold(Future.successful(false))(_.getSettings().asInstanceOf[js.Promise[js.Dynamic]].toFuture.map(parse))

  def setCloseToTray(value: Boolean): Future[Boolean] =
    bridge.fold(Future.successful(false)) { bridge =>
      bridge
        .setSettings(js.Dynamic.literal(closeToTray = value))
        .asInstanceOf[js.Promise[js.Dynamic]]
        .toFuture
        .map(parse)
    }

  /** One event each time "Sync now" is chosen in the tray menu; empty without the Tauri app. */
  val syncRequests: EventStream[Unit] = trayEvents("onSync")

  /** One event each time "Backend status" is chosen in the tray menu; empty without the Tauri app. */
  val openStatusRequests: EventStream[Unit] = trayEvents("onOpenStatus")

  /** One event each time "Team daily" is chosen in the tray menu; empty without the Tauri app. */
  val openTeamDailyRequests: EventStream[Unit] = trayEvents("onOpenTeamDaily")

  /** One event each time "Slacker" is chosen in the tray menu; empty without the Tauri app. */
  val openSlackerRequests: EventStream[Unit] = trayEvents("onOpenSlacker")

  /** `subscribe` is a function of the bridge that takes the callback and answers the function that stops listening. */
  private def trayEvents(subscribe: String): EventStream[Unit] =
    bridge.fold[EventStream[Unit]](EventStream.empty) { bridge =>
      var unsubscribe: Option[js.Function0[js.Any]] = None
      EventStream.fromCustomSource[Unit](
        start = (fireEvent, _, _, _) =>
          unsubscribe = Some(
            bridge
              .applyDynamic(subscribe)((() => fireEvent(())): js.Function0[Unit])
              .asInstanceOf[js.Function0[js.Any]]
          ),
        stop = _ => {
          unsubscribe.foreach(_())
          unsubscribe = None
        }
      )
    }

  private def parse(raw: js.Dynamic): Boolean = raw.closeToTray.asInstanceOf[Boolean]
}
