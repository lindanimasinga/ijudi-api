package io.curiousoft.izinga.recon

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import java.io.PrintWriter
import java.io.StringWriter

/**
 * REQ-01 / HOTFIX-1.23.1: Revert BUG-7 (commit 2bca9bb4) RFC 4180 quoting.
 *
 * FNB BInSol rejects double-quoted fields with error 1506 "Invalid Item Amount".
 * csvAppend must write each field unquoted with a plain `,` separator.
 * Embedded commas, double-quote characters, and CR/LF characters are stripped;
 * leading/trailing whitespace is trimmed.
 *
 * Trade-off (see CHANGELOG [1.23.1]): a field value that contained a comma
 * (e.g. a store name "Food & Co, Durban") will have its comma stripped rather
 * than quoted.
 */
class CsvWriterQuotingTest {

    @Test
    fun `REQ-01 - plain field is written without double quotes`() {
        val sw = StringWriter()
        val writer = PrintWriter(sw)

        writer.csvAppend("FoodStore")

        val output = sw.toString()
        assertEquals("FoodStore,", output)
        assertFalse(output.contains("\""), "No double-quote characters allowed")
    }

    @Test
    fun `REQ-01 - field containing comma has comma stripped`() {
        val sw = StringWriter()
        val writer = PrintWriter(sw)

        writer.csvAppend("Food & Co, Durban")

        val output = sw.toString()
        // Comma is stripped from the value; the trailing , is the column separator
        assertEquals("Food & Co Durban,", output)
        assertFalse(output.contains("\""), "No double-quote characters allowed")
    }

    @Test
    fun `REQ-01 - field containing double-quote character has it stripped`() {
        val sw = StringWriter()
        val writer = PrintWriter(sw)

        writer.csvAppend("He said \"hello\"")

        val output = sw.toString()
        assertEquals("He said hello,", output)
        assertFalse(output.contains("\""), "No double-quote characters allowed")
    }

    @Test
    fun `REQ-01 - multiple fields each written as plain unquoted cell`() {
        val sw = StringWriter()
        val writer = PrintWriter(sw)

        writer.csvAppend("FoodStore", "0812345678", "1", "250655", "1500.00")

        val output = sw.toString()
        assertEquals("FoodStore,0812345678,1,250655,1500.00,", output)
        assertFalse(output.contains("\""), "No double-quote characters allowed")
    }

    @Test
    fun `REQ-01 - empty field produces empty cell with separator`() {
        val sw = StringWriter()
        val writer = PrintWriter(sw)

        writer.csvAppend("")

        val output = sw.toString()
        assertEquals(",", output)
        assertFalse(output.contains("\""), "No double-quote characters allowed")
    }

    @Test
    fun `REQ-01 - field containing CR and LF has them stripped`() {
        val sw = StringWriter()
        val writer = PrintWriter(sw)

        writer.csvAppend("Line1\r\nLine2")

        val output = sw.toString()
        assertEquals("Line1Line2,", output)
        assertFalse(output.contains("\""), "No double-quote characters allowed")
    }

    @Test
    fun `REQ-01 - field containing LF only has it stripped`() {
        val sw = StringWriter()
        val writer = PrintWriter(sw)

        writer.csvAppend("Line1\nLine2")

        val output = sw.toString()
        assertEquals("Line1Line2,", output)
        assertFalse(output.contains("\""), "No double-quote characters allowed")
    }

    @Test
    fun `REQ-01 - field with leading and trailing whitespace is trimmed`() {
        val sw = StringWriter()
        val writer = PrintWriter(sw)

        writer.csvAppend("  FoodStore  ")

        val output = sw.toString()
        assertEquals("FoodStore,", output)
    }

    @Test
    fun `REQ-01 - field with only quotes and commas produces empty cell`() {
        val sw = StringWriter()
        val writer = PrintWriter(sw)

        writer.csvAppend("\",\"")

        val output = sw.toString()
        assertEquals(",", output)
    }
}
