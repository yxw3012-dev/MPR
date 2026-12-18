/* SPDX-License-Identifier: AGPL-3.0-or-later */
import app.infinity.mpvz.catalog.nuvio.runtime.js.JsBindings;

/** Source-file-mode helper to retrieve the exact Kotlin-generated polyfill in the host lab. */
class PrintBindings {
    public static void main(String[] args) {
        System.out.print(JsBindings.INSTANCE.getStaticPolyfillCode());
    }
}
