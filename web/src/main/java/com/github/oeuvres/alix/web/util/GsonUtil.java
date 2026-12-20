package com.github.oeuvres.alix.web.util;

import java.io.IOException;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.stream.JsonWriter;

/**
 * Shared Gson configuration and helpers for streaming JSON serialization.
 * Integer counts retain their original precision; non-finite floating-point
 * values are written as JSON null.
 */
public final class GsonUtil
{
    /** Configured, thread-safe Gson instance shared by all web operations. */
    public static final Gson GSON = new GsonBuilder()
        .disableHtmlEscaping()
        .serializeNulls()
        .setPrettyPrinting()
        .create();

    /**
     * Prevents instantiation of this utility class.
     */
    private GsonUtil() {}

    /**
     * Writes a floating-point vector as a JSON array, with null for non-finite values.
     * @param json target JSON writer
     * @param values floating-point values
     * @throws IOException if writing fails
     */
    public static void array(final JsonWriter json, final double[] values) throws IOException
    {
        json.beginArray();
        for (final double value : values) number(json, value);
        json.endArray();
    }

    /**
     * Writes an integer vector as a JSON array.
     * @param json target JSON writer
     * @param values integer values
     * @throws IOException if writing fails
     */
    public static void array(final JsonWriter json, final int[] values) throws IOException
    {
        json.beginArray();
        for (final int value : values) json.value(value);
        json.endArray();
    }

    /**
     * Writes a long vector as a JSON array without conversion to double.
     * @param json target JSON writer
     * @param values long integer values
     * @throws IOException if writing fails
     */
    public static void array(final JsonWriter json, final long[] values) throws IOException
    {
        json.beginArray();
        for (final long value : values) json.value(value);
        json.endArray();
    }

    /**
     * Writes a finite number, or JSON null for NaN and either infinity.
     * @param json target JSON writer
     * @param value number to write
     * @throws IOException if writing fails
     */
    public static void number(final JsonWriter json, final double value) throws IOException
    {
        if (Double.isFinite(value)) json.value(value);
        else json.nullValue();
    }

    /**
     * Writes a number rounded to the requested fractional precision, or JSON
     * null for a non-finite value. Uses Math.round semantics (ties towards
     * positive infinity). If the scaled value exceeds the long range, writes
     * the original double rather than saturating it.
     * @param json target JSON writer
     * @param value number to write
     * @param decimals number of fractional digits (0 to 308)
     * @throws IllegalArgumentException if the number of fractional digits is out of range
     * @throws IOException if writing fails
     */
    public static void number(final JsonWriter json, final double value, final int decimals) throws IOException
    {
        if (decimals < 0 || decimals > 308) throw new IllegalArgumentException("decimals: " + decimals);
        if (!Double.isFinite(value)) {
            json.nullValue();
            return;
        }
        final double factor = Math.pow(10, decimals);
        final double scaled = value * factor;
        if (scaled >= -0x1p63 && scaled < 0x1p63) {
            json.value(Math.round(scaled) / factor);
        }
        else {
            json.value(value);
        }
    }
}
