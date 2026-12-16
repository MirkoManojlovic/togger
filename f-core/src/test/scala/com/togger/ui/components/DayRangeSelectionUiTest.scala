package com.togger.ui.components

import com.raquo.laminar.api.L._
import com.togger.dto.LogEntryDto
import com.togger.logentry.LogEntryStatus
import com.togger.ui.task.TgDateFormater
import org.scalajs.dom
import org.scalatest.Assertion
import org.scalatest.matchers.should.Matchers
import org.scalatest.wordspec.AnyWordSpec

import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.util.UUID

/** Picking ranges by clicking the real calendars. */
class DayRangeSelectionUiTest extends AnyWordSpec with Matchers {

  private val monday = LocalDate.of(2026, 12, 7)
  private def december(day: Int): LocalDate = LocalDate.of(2026, 12, day)

  private def mounted(content: HtmlElement)(body: dom.Element => Assertion): Assertion = {
    val container = dom.document.createElement("div")
    dom.document.body.appendChild(container)
    val root = render(container, content)
    try body(container)
    finally {
      root.unmount()
      val _ = dom.document.body.removeChild(container)
    }
  }

  private def all(container: dom.Element, selector: String): Seq[dom.html.Element] = {
    val found = container.querySelectorAll(selector)
    (0 until found.length).map(found(_).asInstanceOf[dom.html.Element])
  }

  private def button(container: dom.Element, text: String): dom.html.Element =
    all(container, "button").find(_.textContent == text).getOrElse(fail(s"no button '$text'"))

  "The multi-day picker" should {
    "add a range to the picked days, still toggle single days and report them on OK" in {
      var confirmed = Set.empty[LocalDate]
      var closed = 0
      val popup = MultiCalendarPickerPopup(
        initialMonth = monday,
        today = monday,
        tgDateFormater = new TgDateFormater,
        onConfirm = days => confirmed = days,
        onClose = () => closed += 1,
        selected = Set(december(1)),
        isDisabled = _ == december(9)
      )
      mounted(popup.element) { container =>
        button(container, "Range").click()
        button(container, "11").click()
        container.textContent should include("Start: Dec 11, 2026")
        container.textContent should include("Now click the end date")
        button(container, "7").click()
        button(container, "Pick days").click()
        button(container, "10").click()
        button(container, "15").click()
        closed shouldBe 0
        button(container, "OK").click()
        confirmed shouldBe Set(1, 7, 8, 11, 15).map(december)
      }
    }

    "forget a started range when the mode is switched" in {
      var confirmed = Set.empty[LocalDate]
      val popup = MultiCalendarPickerPopup(
        initialMonth = monday,
        today = monday,
        tgDateFormater = new TgDateFormater,
        onConfirm = days => confirmed = days,
        onClose = () => ()
      )
      mounted(popup.element) { container =>
        button(container, "Range").click()
        button(container, "7").click()
        button(container, "Pick days").click()
        button(container, "Range").click()
        button(container, "10").click()
        button(container, "11").click()
        button(container, "OK").click()
        confirmed shouldBe Set(december(10), december(11))
      }
    }
  }

  "The tiny calendar with its selection panel" should {
    "pick a range that runs over two pages of weeks" in {
      val written = Instant.parse("2026-12-07T10:00:00Z")
      val entry = LogEntryDto(
        UUID.randomUUID(),
        UUID.randomUUID(),
        UUID.randomUUID(),
        written,
        UUID.randomUUID(),
        "",
        LogEntryStatus.InProgress,
        written,
        monday
      )
      val workDays =
        Set(DayOfWeek.MONDAY, DayOfWeek.TUESDAY, DayOfWeek.WEDNESDAY, DayOfWeek.THURSDAY, DayOfWeek.FRIDAY)
      val upcoming = (1 to 32).map(offset => monday.plusDays(offset.toLong)).filter(d => workDays(d.getDayOfWeek))
      val selection = DaySelectionState(selectable = () => upcoming.toSet)
      val calendar = new LogEntryCalendarComponent(
        Seq(entry),
        new TgDateFormater,
        workDays,
        extraDays = upcoming,
        daySelection = Some(selection)
      )
      val panel = new DaySelectionPanel(selection, Val(Nil), Val(true), "", _ => (), new TgDateFormater)

      mounted(div(calendar.tinyElement, panel.element)) { container =>
        def clickDay(day: String): Unit =
          all(container, "div.h-10")
            .find(cell => cell.querySelector("span").textContent.split(" ").head == day)
            .getOrElse(fail(s"no day $day"))
            .click()

        button(container, "Select days").click()
        button(container, "Range").click()
        all(container, "button[aria-label='Back 4 weeks']").head.click()
        clickDay("10")
        container.textContent should include("Now click the end date")
        all(container, "button[aria-label='Forward 4 weeks']").head.click()
        clickDay("15")
        selection.selectionVar.now().picked shouldBe Set(10, 11, 14, 15).map(december)

        button(container, "View").click()
        selection.rangeVar.now() shouldBe false
        selection.selectionVar.now().isEmpty shouldBe true
      }
    }
  }
}
