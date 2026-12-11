package com.togger.ui.task

import com.togger.ui.localstorage.LocalStorageTest
import org.scalatest.matchers.should.Matchers
import org.scalatest.wordspec.AnyWordSpec

import java.util.UUID

class TaskDescriptionDraftStoreTest extends AnyWordSpec with Matchers {

  import TaskDescriptionDraftStore._

  private val accountId = UUID.randomUUID()
  private val id = UUID.randomUUID()

  private def store(storage: LocalStorageTest, scope: String = CreateScope, forId: Option[UUID] = Some(id)) =
    new TaskDescriptionDraftStore(storage, accountId, scope, forId)

  "TaskDescriptionDraftStore" should {
    "give back what was saved" in {
      val s = store(new LocalStorageTest)
      s.save("# Title\n\n- [ ] item")
      s.load() shouldBe Some("# Title\n\n- [ ] item")
    }

    "have no draft before anything was saved" in {
      store(new LocalStorageTest).load() shouldBe None
    }

    "forget the draft when it is cleared" in {
      val s = store(new LocalStorageTest)
      s.save("text")
      s.clear()
      s.load() shouldBe None
    }

    "remove the draft instead of saving a blank one" in {
      val storage = new LocalStorageTest
      val s = store(storage)
      s.save("text")
      s.save("  \n ")
      s.load() shouldBe None
    }

    "ignore corrupt or foreign-version content" in {
      val storage = new LocalStorageTest
      val s = store(storage)
      s.save("text")
      val key = s"${KeyPrefix}$CreateScope-$accountId-$id"
      storage.setItem(key, "{not json")
      s.load() shouldBe None
      storage.setItem(key, """{"version":99,"text":"text"}""")
      s.load() shouldBe None
    }

    "keep scopes, ids and accounts apart" in {
      val storage = new LocalStorageTest
      val create = store(storage)
      create.save("create")
      store(storage, EditScope).load() shouldBe None
      store(storage, forId = Some(UUID.randomUUID())).load() shouldBe None
      store(storage, forId = None).load() shouldBe None
      new TaskDescriptionDraftStore(storage, UUID.randomUUID(), CreateScope, Some(id)).load() shouldBe None
      create.load() shouldBe Some("create")
    }

    "offer a draft only when it differs from the saved description" in {
      offered(Some("new"), "old") shouldBe Some("new")
      offered(Some("same"), "same") shouldBe None
      offered(None, "old") shouldBe None
    }

    "cut a draft to its first lines and count the rest" in {
      excerpt("a\nb\nc\nd\ne") shouldBe (Seq("a", "b", "c"), 2)
      excerpt("a\nb") shouldBe (Seq("a", "b"), 0)
      excerpt("") shouldBe (Seq.empty, 0)
    }
  }
}
