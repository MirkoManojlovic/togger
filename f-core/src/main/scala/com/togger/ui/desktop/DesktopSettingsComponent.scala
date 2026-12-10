package com.togger.ui.desktop

import com.raquo.laminar.api.L._
import com.raquo.laminar.nodes.ReactiveHtmlElement
import com.togger.style.TgCommonStyleJs.heightFitContent
import com.togger.style.TgCommonStyleJs.justifyCenterFlex
import com.togger.ui.auth.TgCard
import com.togger.ui.auth.TgCheckbox
import com.togger.ui.toast.Toast

import scala.scalajs.concurrent.JSExecutionContext.Implicits.queue
import scala.util.Failure
import scala.util.Success

/** The settings of the desktop app that live in Rust (see `DesktopBridge`). */
class DesktopSettingsComponent(toast: Toast) {

  private val closeToTrayVar: Var[Boolean] = Var(true)

  private def load(): Unit =
    DesktopBridge.closeToTray().onComplete {
      case Success(value) => closeToTrayVar.set(value)
      case Failure(error) => toast.error(s"Could not read the desktop settings: ${error.getMessage}")
    }

  private def saveCloseToTray(value: Boolean): Unit = {
    closeToTrayVar.set(value)
    DesktopBridge.setCloseToTray(value).onComplete {
      case Success(saved) => closeToTrayVar.set(saved)
      case Failure(error) =>
        load()
        toast.error(s"Could not save the desktop settings: ${error.getMessage}")
    }
  }

  private def desktopBody =
    div(
      onMountCallback(_ => load()),
      TgCheckbox
        .checkBox(
          closeToTrayVar.signal,
          Observer[Boolean](saveCloseToTray),
          "Keep Togger running in the tray when the window is closed"
        )
        .htmlElement,
      p(
        cls("mt-2 text-sm text-body"),
        "The close button then hides the window and the backend keeps running. Use the tray icon to show the window " +
          "again or to quit. Without it, closing the window quits Togger."
      )
    )

  private val webBody = p(cls("text-sm text-body"), "The tray is only available in the Togger desktop app.")

  def element: ReactiveHtmlElement[org.scalajs.dom.html.Div] =
    div(
      justifyCenterFlex,
      TgCard
        .headerNoFooter(
          header = TgCard.CardHeader.plainText("Desktop", TgCard.CardHeaderSize.H3),
          body = TgCard.HtmlCardContent(if (DesktopBridge.isAvailable) desktopBody else webBody)
        )
        .element
        .amend(cls("w-[32rem] max-w-full"), heightFitContent)
    )

}
