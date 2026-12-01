package com.togger.dbmigration

import cats.effect.IO
import cats.syntax.apply._

/** From 0.6.0: the schema did not change, the data is copied as it is. */
class DbMigration0_7_0 extends DbMigration {
  override val version: SemVer = SemVer(0, 7, 0)

  override def migrate(source: DbConnection, target: DbConnection): IO[Unit] =
    (source.open, target.open).tupled.use { case (from, to) => new TableCopier(CopyRules.noChanges).copy(from, to) }
}
