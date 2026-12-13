package com.togger.dbmigration

/** From 0.7.1: the schema did not change, the data is copied as it is. */
class DbMigration0_8_0 extends DbMigration {
  override val version: SemVer = SemVer(0, 8, 0)
}
