package com.togger.ui.backendstatus

import com.raquo.laminar.api.L._
import com.togger.ui.auth.TgCard
import com.togger.ui.components.TgBadgeColor
import com.togger.ui.components.TgHtmlTable
import com.togger.ui.task.TgDateFormater
import org.scalajs.dom

/** The log files of the desktop app; shown on the status page only when the Tauri bridge is there. */
class BackendLogsComponent(store: LogsStore, dateFormater: TgDateFormater) {
  import BackendLogsComponent._

  private def smallButton(text: String)(onPress: => Unit) =
    button(
      typ("button"),
      cls(
        "text-white bg-brand hover:bg-brand-strong focus:ring-4 focus:ring-brand-medium font-medium rounded-base " +
          "text-xs px-3 py-1.5 focus:outline-none"
      ),
      text,
      onClick --> { _ => onPress }
    )

  private def kindBadge(kind: LogKind) = {
    val color = kindColor(kind)
    span(
      cls(s"${color.bgCls} ${color.textCls} border ${color.borderCls} text-xs font-medium px-2 py-0.5 rounded-base"),
      kind.label
    )
  }

  private def fileRow(entry: LogFileEntry) =
    Seq(
      TgHtmlTable.createTd(kindBadge(entry.kind)),
      TgHtmlTable.createTd(LogFilesModel.startedText(entry, dateFormater)),
      TgHtmlTable.createTd(LogFilesModel.sizeText(entry.sizeBytes)),
      TgHtmlTable.createTd(if (entry.kind.readable) smallButton("View")(store.select(entry)) else emptyNode)
    )

  private val filesTable =
    child <-- store.files.map {
      case None                         => p(cls("text-sm text-body"), "Loading log files...")
      case Some(files) if files.isEmpty => p(cls("text-sm text-body"), "No log files in ~/togger/logs.")
      case Some(files) => TgHtmlTable.tableElement(Seq("Log", "Started", "Size", ""))(files.map(fileRow))
    }

  private def levelCls(level: Option[LogLevel]): String =
    level match {
      case Some(LogLevel.Error | LogLevel.Fatal) => "text-danger"
      case Some(LogLevel.Warn)                   => "text-fg-warning"
      case _                                     => "text-body"
    }

  private def entryView(entry: LogEntryView) =
    div(
      cls(levelCls(entry.level)),
      entry.header.toList.map(header => div(cls("whitespace-pre-wrap break-all"), header)),
      entry.body.map(line => div(cls("whitespace-pre-wrap break-all"), line))
    )

  private def viewer(entry: LogFileEntry) =
    div(
      cls("mt-4"),
      div(
        cls("flex flex-wrap items-center justify-between gap-2 mb-2"),
        h4(
          cls("font-semibold text-heading"),
          s"${entry.kind.label} log, started ${LogFilesModel.startedText(entry, dateFormater)}"
        ),
        div(cls("flex gap-2"), smallButton("Refresh")(store.refreshContent()), smallButton("Close")(store.close()))
      ),
      child.maybe <-- store.content.map(
        _.filter(_.truncated).map(_ =>
          p(cls("mb-2 text-xs text-body"), s"Showing the last ${LogsStore.MaxLines} lines.")
        )
      ),
      div(
        cls("p-3 overflow-auto font-mono text-xs rounded-base border border-default bg-neutral-secondary-soft"),
        maxHeight.px(384),
        dataAttr("log-content") := entry.name,
        child <-- store.content.map {
          case None          => p(cls("text-body"), "Loading...")
          case Some(content) => div(LogFilesModel.groupLines(content.lines).map(entryView))
        },
        store.content --> Observer[Option[LogContent]] { _ => scrollToBottom(entry.name) }
      )
    )

  private def scrollToBottom(name: String): Unit = {
    val _ = dom.window.setTimeout(
      () =>
        Option(dom.document.querySelector(s"""[data-log-content="$name"]""")).foreach(el =>
          el.scrollTop = el.scrollHeight.toDouble
        ),
      0
    )
  }

  def element: HtmlElement =
    div(
      cls("mt-4"),
      onMountBind { _ =>
        store.refreshFiles()
        EventStream.periodic(BackendStatusComponent.RefreshEveryMillis).mapToUnit --> Observer[Unit](_ =>
          store.refreshContent()
        )
      },
      TgCard
        .headerNoFooter(
          header = TgCard.CardHeader.plainText("Logs", TgCard.CardHeaderSize.H3),
          body = TgCard.HtmlCardContent(
            div(
              div(cls("mb-3"), smallButton("Refresh list")(store.refreshFiles())),
              child.maybe <-- store.error.map(_.map(e => p(cls("mb-3 text-sm text-danger"), role("alert"), e))),
              filesTable,
              child <-- store.selected.map(_.fold[Node](emptyNode)(viewer))
            )
          )
        )
        .element
    )
}

object BackendLogsComponent {
  def kindColor(kind: LogKind): TgBadgeColor =
    kind match {
      case LogKind.Backend => TgBadgeColor.Brand
      case LogKind.Mcp     => TgBadgeColor.Indigo
      case LogKind.Archive => TgBadgeColor.Gray
    }
}
