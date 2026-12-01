package com.togger.dbmigration

import cats.effect.IO
import cats.syntax.apply._

/** Moves the data of the previous version's database into the database of [[version]]; the schema is already in place.
  * It describes what changed since the previous release as [[rules]]; the runner chains the rules of every release
  * between the source database and the target (see [[DbMigration.chain]]).
  */
trait DbMigration {
  def version: SemVer

  def rules: CopyRules = CopyRules.noChanges

  def migrate(source: DbConnection, target: DbConnection): IO[Unit] =
    (source.open, target.open).tupled.use { case (from, to) => new TableCopier(rules).copy(from, to) }
}

object DbMigration {

  /** The migrations after `sourceVersion` up to and including `targetVersion`, merged into one, oldest first. */
  def chain(all: List[DbMigration], sourceVersion: SemVer, targetVersion: SemVer): Option[DbMigration] =
    all
      .filter(m => m.version > sourceVersion && m.version <= targetVersion)
      .sortBy(_.version)
      .reduceLeftOption(combine)

  private def combine(first: DbMigration, second: DbMigration): DbMigration = new DbMigration {
    override val version: SemVer = second.version
    override val rules: CopyRules = first.rules.andThen(second.rules)
  }
}

/** What differs between the schema of the previous version and this one. */
final case class CopyRules(
  tableRenames: Map[String, String] = Map.empty,
  columnRenames: Map[(String, String), String] = Map.empty,
  derivedColumns: Map[(String, String), Map[String, AnyRef] => AnyRef] = Map.empty,
  skippedTables: Set[String] = Set.empty
) {

  /** The rules of copying a database through this release and then `next` in one step. A derived column of `next` is
    * given the row as the source database has it, so it must not read a column this release renamed.
    */
  def andThen(next: CopyRules): CopyRules = {
    val producedTables = tableRenames.values.toSet
    val firstInverse = tableRenames.map(_.swap)
    def nextTable(table: String): String = next.tableRenames.getOrElse(table, table)

    val composedRenames =
      tableRenames.map { case (from, mid) => from -> nextTable(mid) } ++
        next.tableRenames.filterNot { case (mid, _) => producedTables.contains(mid) }
    def midTable(table: String): String =
      next.tableRenames.collectFirst { case (mid, t) if t == table => mid }.getOrElse(table)

    val chainedColumns = next.columnRenames.map { case ((table, column), midColumn) =>
      (table, column) -> columnRenames.getOrElse((midTable(table), midColumn), midColumn)
    }
    val consumed = next.columnRenames.map { case ((table, _), midColumn) => (midTable(table), midColumn) }.toSet
    val carriedColumns = columnRenames.collect {
      case ((mid, column), source) if !consumed.contains((mid, column)) => (nextTable(mid), column) -> source
    }
    CopyRules(
      tableRenames = composedRenames.filter { case (from, to) => from != to },
      columnRenames = carriedColumns ++ chainedColumns,
      derivedColumns = derivedColumns.map { case ((table, column), f) => (nextTable(table), column) -> f } ++
        next.derivedColumns,
      skippedTables = skippedTables ++ next.skippedTables.map(mid => firstInverse.getOrElse(mid, mid))
    )
  }
}

object CopyRules {
  val noChanges: CopyRules = CopyRules()
}
