package com.togger.dbmigration

/** From 0.6.0: the schema did not change, the data is copied as it is. */
class DbMigration0_7_0 extends DbMigration {
  override val version: SemVer = SemVer(0, 7, 0)
}
