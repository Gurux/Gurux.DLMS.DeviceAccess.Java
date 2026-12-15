// --------------------------------------------------------------------------
// Gurux Ltd
//
// Copyright (c) Gurux Ltd.
//
// This file is part of Gurux Device Framework.
//
// Commit: $Format:%H$
// Date:   $Format:%cI$
//
// This software is available under either of the following licenses:
//
// 1. GNU General Public License, version 2 only (GPL-2.0-only).
//    See the LICENSE file included with this distribution.
//
// 2. A commercial license granted by Gurux Ltd under a separate written
//    agreement. Use under this option requires a valid commercial license
//    and is governed by the terms of that agreement.
//
// If you have not obtained a commercial license from Gurux Ltd,
// use of this software is governed by GPL-2.0-only.
//
// Commercial licensing: https://www.gurux.fi/
//
// SPDX-License-Identifier: GPL-2.0-only OR LicenseRef-Gurux-Commercial
// --------------------------------------------------------------------------

package gurux.dlms.deviceaccess;

import java.lang.reflect.Array;
import java.nio.file.Path;
import java.text.MessageFormat;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.AbstractMap.SimpleImmutableEntry;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.Map.Entry;
import java.util.ResourceBundle;
import gurux.dlms.GXArray;
import gurux.dlms.GXDLMSClient;
import gurux.dlms.GXDLMSTranslator;
import gurux.dlms.GXStructure;
import gurux.dlms.enums.Conformance;
import gurux.dlms.enums.DataType;
import gurux.dlms.enums.Standard;
import gurux.dlms.objects.GXDLMSCaptureObject;
import gurux.dlms.objects.GXDLMSCompactData;
import gurux.dlms.objects.GXDLMSDemandRegister;
import gurux.dlms.objects.GXDLMSObject;
import gurux.dlms.objects.GXDLMSProfileGeneric;
import gurux.dlms.objects.GXDLMSRegister;
import gurux.dlms.objects.GXXmlWriterSettings;
import gurux.dlms.objects.IGXDLMSBase;

/** Blocking readout helpers invoked exclusively by the owning session worker. */
final class GXReadout {
    /** Prevents construction of this stateless helper. */
    private GXReadout() { }

    /**
     * Connects, reads values, optionally exports XML and always closes the session.
     * @param reader owning session
     * @param output cache and output path, or null
     * @param settings export settings, or null for definitions only
     * @throws Exception if connection, export or cleanup fails
     */
    static void readAll(final GXDLMSReader reader, final Path output,
            final GXXmlWriterSettings settings) throws Exception {
        Exception failure = null;
        try {
            reader.initializeConnection(null);
            if (reader.getAssociationView(output, false)) {
                getScalersAndUnits(reader);
                getProfileGenericColumns(reader);
            }
            getReadOut(reader);
            if (output != null) {
                reader.checkCancelled();
                GXXmlWriterSettings actual = settings;
                if (actual == null) {
                    actual = new GXXmlWriterSettings();
                    actual.setValues(false);
                }
                reader.getClient().getObjects().save(output.toString(), actual);
            }
        } catch (Exception ex) {
            failure = ex;
            throw ex;
        } finally {
            try {
                reader.closeConnection();
            } catch (Exception ex) {
                if (failure != null) {
                    failure.addSuppressed(ex);
                } else {
                    throw ex;
                }
            }
        }
    }

    /**
     * Reads register scalers using multiple references with individual fallback.
     * @param reader owning session
     * @throws Exception if cancelled
     */
    static void getScalersAndUnits(final GXDLMSReader reader) throws Exception {
        List<Entry<GXDLMSObject, Integer>> items = new ArrayList<>();
        reader.trace(message("ReadingScalersAndUnits"));
        for (GXDLMSObject object : reader.getClient().getObjects()) {
            int index = object instanceof GXDLMSDemandRegister ? 4
                    : object instanceof GXDLMSRegister ? 3 : 0;
            if (index != 0 && canRead(reader, object, index)) {
                items.add(new SimpleImmutableEntry<>(object, index));
            }
        }
        if (!items.isEmpty() && reader.getClient().getNegotiatedConformance()
                .contains(Conformance.MULTIPLE_REFERENCES)) {
            try {
                reader.readList(items, null);
                return;
            } catch (Exception ex) {
                reader.checkCancelled();
                reader.getClient().getNegotiatedConformance().remove(Conformance.MULTIPLE_REFERENCES);
            }
        }
        for (Entry<GXDLMSObject, Integer> item : items) {
            reader.checkCancelled();
            try {
                reader.read(item.getKey(), item.getValue(), null);
            } catch (Exception ex) {
                reader.checkCancelled();
                reader.trace(message("ReadFailed", item.getKey().getName(), item.getValue(), ex.getMessage()));
            }
        }
    }

    /**
     * Reads capture definitions while tolerating unsupported profiles.
     * @param reader owning session
     * @throws Exception if cancelled
     */
    static void getProfileGenericColumns(final GXDLMSReader reader) throws Exception {
        for (GXDLMSObject object : reader.getClient().getObjects()) {
            if (object instanceof GXDLMSProfileGeneric profile) {
                reader.checkCancelled();
                try {
                    if (canRead(reader, profile, 3)) {
                        reader.read(profile, 3, null);
                    }
                    StringBuilder columns = new StringBuilder();
                    for (Entry<GXDLMSObject, GXDLMSCaptureObject> column : profile.getCaptureObjects()) {
                        if (columns.length() != 0) {
                            columns.append(" | ");
                        }
                        columns.append(column.getKey().getName()).append(' ')
                                .append(formatValue(column.getKey().getDescription()));
                    }
                    reader.trace(columns.toString());
                } catch (Exception ex) {
                    reader.checkCancelled();
                    reader.trace(message("ReadFailed", profile.getName(), 3, ex.getMessage()));
                }
            }
        }
    }

    /**
     * Reads profile counts and selectively retrieves the first and current-day rows.
     * @param reader owning session
     * @param profiles profiles to read
     * @throws Exception if count reads fail or operation is cancelled
     */
    static void getProfileGenerics(final GXDLMSReader reader,
            final Iterable<GXDLMSProfileGeneric> profiles) throws Exception {
        for (GXDLMSProfileGeneric profile : profiles) {
            reader.checkCancelled();
            long used = canRead(reader, profile, 7) ? ((Number) reader.read(profile, 7, null)).longValue() : -1;
            long capacity = canRead(reader, profile, 8) ? ((Number) reader.read(profile, 8, null)).longValue() : -1;
            reader.trace(message("ProfileEntries", used, capacity));
            if (used == 0 || profile.getCaptureObjects().isEmpty()
                    || !canRead(reader, profile, 2)) {
                continue;
            }
            if (reader.getClient().getNegotiatedConformance().contains(Conformance.SELECTIVE_ACCESS)
                    || reader.getClient().getNegotiatedConformance().contains(Conformance.PARAMETERIZED_ACCESS)) {
                try {
                    showRows(reader, reader.readRowsByEntry(profile, 1, 1, null));
                } catch (Exception ex) {
                    reader.checkCancelled();
                    reader.trace(message("FirstRowFailed", ex.getMessage()));
                }
                try {
                    Date start = Date.from(LocalDate.now().atStartOfDay(ZoneId.systemDefault()).toInstant());
                    Date end = Date.from(LocalDate.of(9999, 12, 31).atStartOfDay(ZoneId.systemDefault()).toInstant());
                    showRows(reader, reader.readRowsByRange(profile, start, end, null));
                } catch (Exception ex) {
                    reader.checkCancelled();
                    reader.trace(message("RangeFailed", ex.getMessage()));
                }
            }
        }
    }

    /**
     * Reads and decodes compact-data definitions and buffers.
     * @param reader owning session
     * @param compact compact-data object
     * @throws Exception if reading or decoding fails
     */
    static void getCompactData(final GXDLMSReader reader, final GXDLMSCompactData compact) throws Exception {
        for (int index : new int[] {3, 5, 2}) {
            reader.checkCancelled();
            if (canRead(reader, compact, index)) {
                reader.read(compact, index, null);
            }
        }
        List<DataType> types = new ArrayList<>();
        for (Entry<GXDLMSObject, GXDLMSCaptureObject> capture : compact.getCaptureObjects()) {
            types.add(capture.getKey().getUIDataType(capture.getValue().getAttributeIndex()));
        }
        for (Object value : GXDLMSCompactData.getData(compact.getTemplateDescription(), compact.getBuffer(),
                reader.getClient().getStandard() == Standard.ITALY)) {
            reader.checkCancelled();
            GXStructure row = (GXStructure) value;
            for (int column = 0; column < Math.min(types.size(), row.size()); ++column) {
                Object cell = row.get(column);
                if (types.get(column) != DataType.NONE && cell instanceof byte[] bytes) {
                    row.set(column, GXDLMSClient.changeType(bytes, types.get(column)));
                } else if (cell instanceof GXArray || cell instanceof GXStructure) {
                    row.set(column, GXDLMSTranslator.valueToXml(cell));
                } else if (cell instanceof byte[] bytes) {
                    row.set(column, GXDLMSTranslator.toHex(bytes));
                }
            }
            reader.trace(formatValue(row));
        }
    }

    /**
     * Reads supported non-profile attributes, continuing after individual failures.
     * @param reader owning session
     * @throws Exception if cancelled
     */
    static void getReadOut(final GXDLMSReader reader) throws Exception {
        for (GXDLMSObject object : reader.getClient().getObjects()) {
            reader.checkCancelled();
            if (object instanceof GXDLMSProfileGeneric) {
                continue;
            }
            if (!(object instanceof IGXDLMSBase base)) {
                reader.trace(message("UnknownInterface", object.getObjectType()));
                continue;
            }
            reader.trace(message("ReadingObject", object.getClass().getSimpleName(), object.getName(), object.getDescription()));
            for (int index : base.getAttributeIndexToRead(true)) {
                reader.checkCancelled();
                try {
                    if (canRead(reader, object, index)) {
                        showValue(reader, reader.read(object, index, null), index);
                    } else {
                        reader.trace(message("NotReadable", object.getName(), index));
                    }
                } catch (Exception ex) {
                    reader.checkCancelled();
                    reader.trace(message("ReadFailed", object.getName(), index, ex.getMessage()));
                }
            }
        }
    }

    /**
     * Formats and traces one attribute value.
     * @param reader owning session
     * @param value attribute value
     * @param index attribute index
     */
    static void showValue(final GXDLMSReader reader, final Object value, final int index) {
        reader.trace(message("AttributeValue", index, formatValue(value)));
    }

    /**
     * Formats nested values with hexadecimal bytes and empty null fields.
     * @param value value to format
     * @return readable representation
     */
    static String formatValue(final Object value) {
        if (value == null) {
            return "";
        }
        if (value instanceof byte[] bytes) {
            return GXDLMSTranslator.toHex(bytes);
        }
        if (value instanceof List<?> values) {
            List<String> parts = new ArrayList<>();
            for (Object item : values) {
                parts.add(formatValue(item));
            }
            return "[" + String.join(", ", parts) + "]";
        }
        if (value.getClass().isArray()) {
            List<String> parts = new ArrayList<>();
            for (int index = 0; index < Array.getLength(value); ++index) {
                parts.add(formatValue(Array.get(value, index)));
            }
            return String.join(", ", parts);
        }
        return value.toString();
    }

    /**
     * Applies the session access-rights policy consistently to convenience reads.
     * @param reader owning session
     * @param object target object
     * @param index attribute index
     * @return whether the attribute may be read
     */
    private static boolean canRead(final GXDLMSReader reader, final GXDLMSObject object, final int index) {
        return !reader.isCheckAccessRights() || GXAccess.allowed(reader.getClient(), object, index, 0);
    }

    /**
     * Traces rows returned by selective access without retaining their buffers.
     * @param reader owning session
     * @param rows returned rows
     */
    private static void showRows(final GXDLMSReader reader, final Object[] rows) {
        if (rows != null) {
            for (Object row : rows) {
                reader.trace(formatValue(row));
            }
        }
    }

    /**
     * Formats a localized complete message using the current locale.
     * @param key resource key
     * @param arguments replacement values
     * @return localized message
     */
    private static String message(final String key, final Object... arguments) {
        Locale locale = Locale.getDefault();
        return new MessageFormat(ResourceBundle.getBundle("gurux.dlms.deviceaccess.Readout", locale)
                .getString(key), locale).format(arguments);
    }
}
