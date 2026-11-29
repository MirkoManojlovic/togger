package com.togger.ui.backendstatus

import com.togger.common.suites.AsyncJsWordSpec
import com.togger.ui.task.TgDateFormater

import java.time.LocalDateTime
import scala.scalajs.js

class LogFilesModelTest extends AsyncJsWordSpec {

  private val formater = new TgDateFormater

  private def entry(startedAt: LocalDateTime) = LogFileEntry("x", LogKind.Backend, startedAt, 1L)

  testNameFromClassName should {
    "show the start time in the American date and 12 hour format" in { _ =>
      LogFilesModel.startedText(entry(LocalDateTime.of(2026, 11, 29, 16, 49, 51)), formater) shouldBe
        "Nov 29, 2026 4:49 PM"
      formater.asAmericanDateTime(LocalDateTime.of(2026, 1, 5, 0, 7)) shouldBe "Jan 5, 2026 12:07 AM"
      formater.asAmericanDateTime(LocalDateTime.of(2026, 1, 5, 12, 0)) shouldBe "Jan 5, 2026 12:00 PM"
      formater.asAmericanDateTime(LocalDateTime.of(2026, 1, 5, 9, 5)) shouldBe "Jan 5, 2026 9:05 AM"
    }

    "show sizes in B, KB and MB" in { _ =>
      LogFilesModel.sizeText(512) shouldBe "512 B"
      LogFilesModel.sizeText(1536) shouldBe "1.5 KB"
      LogFilesModel.sizeText(2L * 1024 * 1024) shouldBe "2.0 MB"
    }

    "parse the entries of the bridge and skip unknown kinds or times" in { _ =>
      val raw = js.Dynamic.literal(
        name = "20261129164951-togger-log.txt",
        kind = "backend",
        startedAt = "2026-11-29T16:49:51",
        sizeBytes = 42
      )
      LogFilesModel.parseEntry(raw) shouldBe Some(
        LogFileEntry("20261129164951-togger-log.txt", LogKind.Backend, LocalDateTime.of(2026, 11, 29, 16, 49, 51), 42)
      )
      LogFilesModel.parseEntry(
        js.Dynamic.literal(name = "a", kind = "other", startedAt = "2026-11-29T16:49:51", sizeBytes = 1)
      ) shouldBe None
      LogFilesModel.parseEntry(
        js.Dynamic.literal(name = "a", kind = "mcp", startedAt = "nope", sizeBytes = 1)
      ) shouldBe None
    }

    "mark only the archives as not readable" in { _ =>
      LogKind.all.filterNot(_.readable) shouldBe List(LogKind.Archive)
    }

    "copy the shown lines as text, one per line" in { _ =>
      LogFilesModel.copyText(LogContent(List("a", "    b", "c"), truncated = true)) shouldBe "a\n    b\nc"
      LogFilesModel.copyText(LogContent(Nil, truncated = false)) shouldBe ""
    }

    "group a log line with its indented message lines and read its level" in { _ =>
      val lines = List(
        "    cut off message",
        "2026.11.29 16:49:52:502 main INFO com.togger.BackendApp.run:18",
        "    started",
        "2026.11.29 16:49:53:100 io-compute-1 ERROR com.togger.X.y:5",
        "    boom",
        "    at line"
      )
      val entries = LogFilesModel.groupLines(lines)
      entries.map(_.level) shouldBe List(None, Some(LogLevel.Info), Some(LogLevel.Error))
      entries.head shouldBe LogEntryView(None, None, List("    cut off message"))
      entries(2).body shouldBe List("    boom", "    at line")
      LogFilesModel.groupLines(Nil) shouldBe Nil
    }
  }
}
