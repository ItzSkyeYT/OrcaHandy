package dev.skye.orcahandy.core

/** The steps this print goes through before printing, as Bambu Handy lists them (`stg`, `stg_cur`); empty once it prints. */
fun PrinterStatus.printSteps(): List<PrintStep> = dev.skye.orcahandy.core.lan.BambuReport.steps(stagePlan, stageNow)
