package app.infinity.mpvz.catalog.nuvio.runtime.crypto

import com.dokar.quickjs.QuickJs
import com.dokar.quickjs.binding.function
import app.infinity.mpvz.catalog.nuvio.runtime.host.HostModule

internal class CryptoBridge(private val validate: (String, List<Any?>) -> Unit = { _, _ -> }) : HostModule {
    override fun register(runtime: QuickJs) {
        // Hex transport keeps binary data stable across the QuickJS/native bridge.
        runtime.function("__crypto_get_random_values_hex") { args ->
            validate("__crypto_get_random_values_hex", args.toList())
            val length = (args.getOrNull(0) as? Number)?.toInt() ?: 0
            pluginGetRandomValues(length).toHexString()
        }

        runtime.function("__crypto_digest_hex_raw") { args ->
            validate("__crypto_digest_hex_raw", args.toList())
            val algorithm = args.getOrNull(0)?.toString() ?: "SHA256"
            val data = pluginHexToByteArray(args.getOrNull(1)?.toString() ?: "")
            pluginDigest(algorithm, data).toHexString()
        }

        runtime.function("__crypto_hmac_hex_raw") { args ->
            validate("__crypto_hmac_hex_raw", args.toList())
            val algorithm = args.getOrNull(0)?.toString() ?: "SHA256"
            val key = pluginHexToByteArray(args.getOrNull(1)?.toString() ?: "")
            val data = pluginHexToByteArray(args.getOrNull(2)?.toString() ?: "")
            pluginHmac(algorithm, key, data).toHexString()
        }

        runtime.function("__crypto_pbkdf2_hex") { args ->
            validate("__crypto_pbkdf2_hex", args.toList())
            val password = pluginHexToByteArray(args.getOrNull(0)?.toString() ?: "")
            val salt = pluginHexToByteArray(args.getOrNull(1)?.toString() ?: "")
            val iterations = (args.getOrNull(2) as? Number)?.toInt() ?: 1000
            val keySizeBits = (args.getOrNull(3) as? Number)?.toInt() ?: 256
            val algorithm = args.getOrNull(4)?.toString() ?: "SHA256"
            pluginPbkdf2(password, salt, iterations, keySizeBits, algorithm).toHexString()
        }

        runtime.function("__crypto_aes_encrypt_hex") { args ->
            validate("__crypto_aes_encrypt_hex", args.toList())
            val mode = args.getOrNull(0)?.toString() ?: "AES-CBC"
            val key = pluginHexToByteArray(args.getOrNull(1)?.toString() ?: "")
            val iv = pluginHexToByteArray(args.getOrNull(2)?.toString() ?: "")
            val data = pluginHexToByteArray(args.getOrNull(3)?.toString() ?: "")
            pluginAesEncrypt(mode, key, iv, data).toHexString()
        }

        runtime.function("__crypto_aes_decrypt_hex") { args ->
            validate("__crypto_aes_decrypt_hex", args.toList())
            val mode = args.getOrNull(0)?.toString() ?: "AES-CBC"
            val key = pluginHexToByteArray(args.getOrNull(1)?.toString() ?: "")
            val iv = pluginHexToByteArray(args.getOrNull(2)?.toString() ?: "")
            val data = pluginHexToByteArray(args.getOrNull(3)?.toString() ?: "")
            pluginAesDecrypt(mode, key, iv, data).toHexString()
        }

        runtime.function("__crypto_sign_hex") { args ->
            validate("__crypto_sign_hex", args.toList())
            val algorithm = args.getOrNull(0)?.toString() ?: ""
            val privateKey = pluginHexToByteArray(args.getOrNull(1)?.toString() ?: "")
            val data = pluginHexToByteArray(args.getOrNull(2)?.toString() ?: "")
            pluginSign(algorithm, privateKey, data).toHexString()
        }

        runtime.function("__crypto_verify_hex") { args ->
            validate("__crypto_verify_hex", args.toList())
            val algorithm = args.getOrNull(0)?.toString() ?: ""
            val publicKey = pluginHexToByteArray(args.getOrNull(1)?.toString() ?: "")
            val signature = pluginHexToByteArray(args.getOrNull(2)?.toString() ?: "")
            val data = pluginHexToByteArray(args.getOrNull(3)?.toString() ?: "")
            pluginVerify(algorithm, publicKey, signature, data)
        }

        // --- Legacy Hex/String Bridges (Backward Compatibility) ---

        runtime.function("__crypto_digest_hex") { args ->
            validate("__crypto_digest_hex", args.toList())
            val algorithm = args.getOrNull(0)?.toString() ?: "SHA256"
            val data = args.getOrNull(1)?.toString() ?: ""
            runCatching {
                pluginDigestHex(algorithm, data)
            }.getOrDefault("")
        }

        runtime.function("__crypto_hmac_hex") { args ->
            validate("__crypto_hmac_hex", args.toList())
            val algorithm = args.getOrNull(0)?.toString() ?: "SHA256"
            val key = args.getOrNull(1)?.toString() ?: ""
            val data = args.getOrNull(2)?.toString() ?: ""
            runCatching {
                pluginHmacHex(algorithm, key, data)
            }.getOrDefault("")
        }

        runtime.function("__crypto_base64_encode") { args ->
            validate("__crypto_base64_encode", args.toList())
            val data = args.getOrNull(0)?.toString() ?: ""
            runCatching {
                pluginBase64Encode(data)
            }.getOrDefault("")
        }

        runtime.function("__crypto_base64_decode") { args ->
            validate("__crypto_base64_decode", args.toList())
            val data = args.getOrNull(0)?.toString() ?: ""
            runCatching {
                pluginBase64Decode(data)
            }.getOrDefault("")
        }

        runtime.function("__crypto_utf8_to_hex") { args ->
            validate("__crypto_utf8_to_hex", args.toList())
            val data = args.getOrNull(0)?.toString() ?: ""
            runCatching {
                pluginUtf8ToHex(data)
            }.getOrDefault("")
        }

        runtime.function("__crypto_hex_to_utf8") { args ->
            validate("__crypto_hex_to_utf8", args.toList())
            val data = args.getOrNull(0)?.toString() ?: ""
            runCatching {
                pluginHexToUtf8(data)
            }.getOrDefault("")
        }
    }
}

private fun ByteArray.toHexString(): String =
    joinToString(separator = "") { byte ->
        byte.toUByte().toString(16).padStart(2, '0')
    }
