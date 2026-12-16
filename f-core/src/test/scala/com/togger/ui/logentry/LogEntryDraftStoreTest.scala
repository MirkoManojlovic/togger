package com.togger.ui.logentry

import com.togger.ui.localstorage.LocalStorage
import org.scalatest.matchers.should.Matchers
import org.scalatest.wordspec.AnyWordSpec

import java.time.LocalDate
import java.util.UUID
import scala.collection.mutable

class LogEntryDraftStoreTest extends AnyWordSpec with Matchers {

  private val monday = LocalDate.of(2026, 12, 14)
  private val saved = LogEntryDraft("", "1", List(monday))
  private val typed = saved.copy(text = "half a sentence")

  private def storage(): LocalStorage = new LocalStorage {
    private val items = mutable.Map.empty[String, String]
    def getItem(key: String): Option[String] = items.get(key)
    def setItem(key: String, value: String): Unit = items.update(key, value)
    def removeItem(key: String): Unit = items.remove(key): Unit
  }

  "LogEntryDraftStore" should {
    "load what was saved, apart for the new entry and each saved one" in {
      val items = storage()
      val (account, task) = (UUID.randomUUID(), UUID.randomUUID())
      val newEntry = new LogEntryDraftStore(items, account, task, None)
      newEntry.save(typed, saved)
      newEntry.load() shouldBe Some(typed)
      new LogEntryDraftStore(items, account, task, Some(UUID.randomUUID())).load() shouldBe None
    }

    "remove the draft of a form that is as saved, and on clear" in {
      val store = new LogEntryDraftStore(storage(), UUID.randomUUID(), UUID.randomUUID(), None)
      store.save(typed, saved)
      store.save(saved, saved)
      store.load() shouldBe None
      store.save(typed, saved)
      store.clear()
      store.load() shouldBe None
    }
  }

  "LogEntryDraft.keeping" should {
    "drop the days that can't be used and fall back when none is left" in {
      val two = typed.copy(dates = List(monday, monday.plusDays(1)))
      two.keeping(_ != monday, List(monday.plusDays(5))).dates shouldBe List(monday.plusDays(1))
      two.keeping(_ => false, List(monday.plusDays(5))).dates shouldBe List(monday.plusDays(5))
    }
  }
}
