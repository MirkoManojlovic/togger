package com.togger.ui.components

import com.raquo.laminar.api.L._
import com.togger.ui.modal.ModalFactory
import com.togger.ui.modal.PlainModalVariant
import com.togger.ui.modal.PlainTextModalMessage
import com.togger.ui.task.TaskDescriptionDraftStore

/** The warning above an editor that a stored draft differs from what is saved, with a look at its first lines and the
  * choice to restore it or, after a confirmation, to discard it.
  */
object DraftOfferNote {

  def apply(
    message: String,
    text: String,
    discardQuestion: String,
    modalFactory: ModalFactory,
    onRestore: () => Unit,
    onDiscard: () => Unit
  ): HtmlElement = {
    val buttonCls = "font-medium leading-5 rounded-base text-xs px-3 py-1 border border-warning-subtle"
    val expanded = Var(false)
    val (shortLines, hidden) = TaskDescriptionDraftStore.excerpt(text)
    val allLines = text.linesIterator.toSeq
    div(
      cls("text-xs text-fg-warning bg-warning-soft border-b border-warning-subtle"),
      div(
        cls("flex items-center gap-2 px-3 py-2"),
        span(cls("grow"), message),
        button(
          typ("button"),
          cls(buttonCls, "hover:bg-warning-medium"),
          "Discard",
          onClick --> Observer[Any] { _ =>
            modalFactory.plainModal(
              message = PlainTextModalMessage(discardQuestion),
              title = "Discard draft",
              variant = PlainModalVariant.Danger,
              confirmButtonMsg = "Discard",
              cancelButtonMsg = "Keep"
            ) { close =>
              close()
              onDiscard()
            }
          }
        ),
        button(
          typ("button"),
          cls(buttonCls, "bg-warning-medium font-semibold hover:brightness-110"),
          "Restore",
          onClick --> Observer[Any](_ => onRestore())
        )
      ),
      div(
        cls("px-3 pb-2"),
        div(
          cls("border-s-2 border-warning-subtle ps-2 font-mono whitespace-pre-wrap break-words"),
          child.text <-- expanded.signal.map(open => (if (open) allLines else shortLines).mkString("\n"))
        ),
        if (hidden > 0)
          button(
            typ("button"),
            cls("mt-1 underline"),
            child.text <-- expanded.signal.map(open => if (open) "Show less" else s"Show all ${allLines.size} lines"),
            onClick --> Observer[Any](_ => expanded.update(!_))
          )
        else emptyNode
      )
    )
  }
}
