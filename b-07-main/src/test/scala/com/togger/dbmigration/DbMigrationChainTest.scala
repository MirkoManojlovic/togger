package com.togger.dbmigration

import org.scalatest.matchers.should.Matchers
import org.scalatest.wordspec.AnyWordSpec

class DbMigrationChainTest extends AnyWordSpec with Matchers {
  private def migration(v: SemVer, r: CopyRules): DbMigration = new DbMigration {
    override val version: SemVer = v
    override val rules: CopyRules = r
  }

  private val v1 = SemVer(1, 0, 0)
  private val v2 = SemVer(2, 0, 0)
  private val v3 = SemVer(3, 0, 0)

  "DbMigration.chain" should {
    "take only the migrations after the source up to the target" in {
      val all = List(v1, v2, v3).map(migration(_, CopyRules.noChanges))
      DbMigration.chain(all, v1, v3).map(_.version) shouldBe Some(v3)
      DbMigration.chain(all, v3, v3) shouldBe None
    }

    "keep the rules of every skipped release" in {
      val derive: Map[String, AnyRef] => AnyRef = _ => "x"
      val first = migration(v1, CopyRules(derivedColumns = Map(("log_entry", "log_date") -> derive)))
      val second = migration(v2, CopyRules.noChanges)
      val rules = DbMigration.chain(List(first, second), SemVer(0, 0, 0), v2).get.rules
      rules.derivedColumns.keySet shouldBe Set(("log_entry", "log_date"))
    }

    "compose renames across releases" in {
      val first = CopyRules(tableRenames = Map("a" -> "b"), columnRenames = Map(("b", "y") -> "x"))
      val second = CopyRules(tableRenames = Map("b" -> "c"), columnRenames = Map(("c", "z") -> "y"))
      val merged = first.andThen(second)
      merged.tableRenames shouldBe Map("a" -> "c")
      merged.columnRenames shouldBe Map(("c", "z") -> "x")
    }
  }
}
