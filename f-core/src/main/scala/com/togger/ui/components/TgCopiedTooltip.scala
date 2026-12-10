package com.togger.ui.components

import com.raquo.laminar.api.L._
import org.scalajs.dom

import scala.scalajs.js

/** The small "Copied to clipboard" bubble above a copy button. [[wrap]] puts a button into a relative box and the bubble
  * above it, shown for a moment after [[copy]] wrote the text.
  */
object TgCopiedTooltip {

  private val FeedbackMillis = 1500

  /** Writes `text` to the clipboard and turns `copiedVar` on for a moment. */
  def copy(text: String, copiedVar: Var[Boolean]): Unit = {
    val _ = dom.window.navigator.clipboard.writeText(text)
    copiedVar.set(true)
    val _ = js.timers.setTimeout(FeedbackMillis.toDouble)(copiedVar.set(false))
  }

  def wrap(copiedVar: Var[Boolean], copyButton: HtmlElement): HtmlElement =
    span(
      cls("relative inline-flex"),
      copyButton,
      child.maybe <-- copiedVar.signal.map { copied =>
        Option.when(copied)(
          span(
            cls(
              "absolute bottom-full left-1/2 -translate-x-1/2 mb-1 z-10 px-2 py-1 rounded-base " +
                "bg-neutral-primary-soft border border-default shadow-xs text-xs font-normal text-body " +
                "whitespace-nowrap pointer-events-none"
            ),
            role("status"),
            "Copied to clipboard"
          )
        )
      }
    )
}
