package com.togger.ui.components

import org.scalatest.matchers.should.Matchers
import org.scalatest.wordspec.AnyWordSpec

import java.time.LocalDate

class DaySelectionTest extends AnyWordSpec with Matchers {

  private val monday = LocalDate.of(2026, 10, 5)
  private def day(offset: Int): LocalDate = monday.plusDays(offset.toLong)
  private val anyDay: LocalDate => Boolean = _ => true

  "DaySelection.toggle" should {
    "add a selectable day and remove it again" in {
      val picked = DaySelection().toggle(day(1), anyDay)
      picked.picked shouldBe Set(day(1))
      picked.toggle(day(1), anyDay).picked shouldBe Set.empty
    }

    "ignore a day that is not selectable" in {
      DaySelection().toggle(day(1), _ != day(1)).picked shouldBe Set.empty
    }

    "still remove a picked day that stopped being selectable" in {
      DaySelection(Set(day(1))).toggle(day(1), _ => false).picked shouldBe Set.empty
    }

    "stop adding at the maximum" in {
      val full = DaySelection(Set(day(1)), maxPicked = 1)
      full.toggle(day(2), anyDay) shouldBe full
    }
  }

  "DaySelection.clickRange" should {
    def range(from: Int, to: Int, selectable: LocalDate => Boolean = anyDay): DaySelection =
      DaySelection().clickRange(day(from), selectable).clickRange(day(to), selectable)

    "mark the start on the first click without picking it" in {
      val started = DaySelection().clickRange(day(1), anyDay)
      started.anchor shouldBe Some(day(1))
      started.isEmpty shouldBe true
    }

    "pick every day from the start to the end, both included" in {
      val picked = range(1, 3)
      picked.picked shouldBe Set(day(1), day(2), day(3))
      picked.anchor shouldBe None
    }

    "remove a picked day on a click without a start" in {
      val removed = range(1, 3).clickRange(day(2), anyDay)
      removed.picked shouldBe Set(day(1), day(3))
      removed.anchor shouldBe None
    }

    "take a picked day as the end once a range is started" in {
      val started = DaySelection(Set(day(3))).clickRange(day(1), anyDay)
      started.clickRange(day(3), anyDay).picked shouldBe Set(day(1), day(2), day(3))
    }

    "accept an end before the start" in {
      range(3, 1).picked shouldBe Set(day(1), day(2), day(3))
    }

    "pick one day when it is both ends" in {
      range(2, 2).picked shouldBe Set(day(2))
    }

    "skip the days inside that are not selectable" in {
      range(1, 4, _ != day(2)).picked shouldBe Set(day(1), day(3), day(4))
    }

    "ignore a day that is not selectable as either end" in {
      val selectable: LocalDate => Boolean = _ != day(2)
      DaySelection().clickRange(day(2), selectable) shouldBe DaySelection()
      val started = DaySelection().clickRange(day(1), selectable)
      started.clickRange(day(2), selectable) shouldBe started
    }

    "add to the days already picked" in {
      DaySelection(Set(day(9))).clickRange(day(1), anyDay).clickRange(day(2), anyDay).picked shouldBe
        Set(day(1), day(2), day(9))
    }

    "keep the oldest days of the range up to the maximum" in {
      val started = DaySelection(Set(day(9)), maxPicked = 3).clickRange(day(5), anyDay)
      started.clickRange(day(1), anyDay).picked shouldBe Set(day(1), day(2), day(9))
    }

    "lose the start on dropAnchor, clear and replaceWith" in {
      val started = DaySelection().clickRange(day(1), anyDay)
      started.dropAnchor.anchor shouldBe None
      started.clear.anchor shouldBe None
      started.replaceWith(List(day(2)), anyDay).anchor shouldBe None
    }
  }

  "DaySelection.click" should {
    "toggle a day, or take it as an end of a range" in {
      DaySelection().click(day(1), range = false, anyDay).picked shouldBe Set(day(1))
      DaySelection().click(day(1), range = true, anyDay).anchor shouldBe Some(day(1))
    }
  }

  "DaySelectionState" should {
    "pick a range after switching to ranges and drop its start on switching back" in {
      val state = DaySelectionState(selectable = () => anyDay)
      state.setRange(true)
      state.click(day(1))
      state.setRange(false)
      state.selectionVar.now().anchor shouldBe None
      state.setRange(true)
      state.click(day(1))
      state.click(day(2))
      state.selectionVar.now().picked shouldBe Set(day(1), day(2))
      state.turnOff()
      state.rangeVar.now() shouldBe false
      state.selectionVar.now().isEmpty shouldBe true
    }
  }

  "DaySelection.replaceWith" should {
    "pick exactly the selectable days up to the maximum" in {
      DaySelection(Set(day(9))).replaceWith(List(day(1), day(2), day(3)), _ != day(2)).picked shouldBe
        Set(day(1), day(3))
      DaySelection(maxPicked = 2).replaceWith(List(day(1), day(2), day(3)), anyDay).picked.size shouldBe 2
    }
  }

  "DaySelection.keeping and clear" should {
    "drop days that stopped being selectable and clear all" in {
      DaySelection(Set(day(1), day(2))).keeping(_ == day(2)).picked shouldBe Set(day(2))
      DaySelection(Set(day(1))).clear.isEmpty shouldBe true
    }
  }

  "DaySelectionChips.of" should {
    "offer the rest of the week, the next days and all of them" in {
      // Monday the 5th is current; selectable are Tue-Fri and the following Mon-Wed, in that order
      val selectable = List(1, 2, 3, 4, 7, 8, 9).map(day)
      val chips = DaySelectionChips.of(monday, selectable)
      chips.map(_.label) shouldBe List("Rest of this week", "Next 5 days", "All remaining days")
      chips.head.days shouldBe List(1, 2, 3, 4).map(day)
      chips(1).days shouldBe List(1, 2, 3, 4, 7).map(day)
      chips(2).days shouldBe selectable
    }

    "keep the walking order of the screen" in {
      val selectable = List(4, 3, 2, 1).map(day)
      DaySelectionChips.of(monday, selectable).head.days shouldBe selectable
    }

    "leave out a pick without days or with the same days as an earlier one" in {
      DaySelectionChips.of(monday, List(day(1), day(2))).map(_.label) shouldBe List("Rest of this week")
      DaySelectionChips.of(monday, Nil) shouldBe Nil
    }

    "append the extra picks" in {
      val extra = List(DayChip("Until the due date", List(day(1))))
      DaySelectionChips.of(monday, List(day(1), day(2)), extra).map(_.label) shouldBe
        List("Rest of this week", "Until the due date")
    }
  }
}
