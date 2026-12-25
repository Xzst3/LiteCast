/* SPDX-License-Identifier: GPL-3.0-only */
package io.github.litecast.dlna;

import java.nio.charset.Charset;

/** Keep the wire encoding explicit on Android versions without StandardCharsets (API 19). */
final class DlnaCharsets {
    static final Charset US_ASCII = Charset.forName("US-ASCII");
    static final Charset UTF_8 = Charset.forName("UTF-8");

    private DlnaCharsets() {}
}
