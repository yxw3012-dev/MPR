/* SPDX-License-Identifier: AGPL-3.0-or-later */
package app.infinity.mpvz.music

import kotlinx.serialization.Serializable

@Serializable data class MusicSourcePermissions(val publicInternet: Boolean = false, val insecureHttp: Boolean = false)
@Serializable data class MusicSourceAuthorization(
  val sourceId: String, val digest: String, val permissions: MusicSourcePermissions,
  val policyVersion: Int, val consentId: String, val grantedAt: Long,
)

internal const val MUSIC_SOURCE_POLICY_VERSION = 1
internal fun MusicSource.requireAuthorization(code: String? = null): MusicSourceAuthorization {
  val grant = authorization ?: error("请先明确授权此音源")
  require(grant.sourceId == id && grant.digest == digest && digest.matches(Regex("[a-f0-9]{64}")) &&
    grant.policyVersion == MUSIC_SOURCE_POLICY_VERSION && grant.consentId.isNotBlank()) { "音源内容或权限策略已变化，请重新授权" }
  require(!grant.permissions.insecureHttp || grant.permissions.publicInternet) { "HTTP 权限需要网络授权" }
  if (code != null) require(musicSourceDigest(code.toByteArray(Charsets.UTF_8)) == grant.digest) { "音源内容与授权摘要不一致" }
  return grant
}

/** A legacy enabled flag never becomes consent. Migration does not evaluate or delete a source. */
internal fun musicSourceAuthorizationMigration(source: MusicSource): MusicSource =
  if (runCatching { source.requireAuthorization() }.isSuccess) source
  else source.copy(enabled = false, status = "待明确授权")

/** Host-native limits apply before crypto allocations/work, independent of the JS timeout. */
internal class MusicSourceHostBudget {
  private var calls = 0
  private var characters = 0L
  @Synchronized fun check(name: String, args: List<Any?>) {
    require(++calls <= 256) { "音源宿主调用次数超限" }
    val strings = args.map { it?.toString().orEmpty() }
    require(strings.all { it.length <= 256 * 1024 }) { "音源宿主参数过大" }
    characters += strings.sumOf { it.length.toLong() }
    require(characters <= 2L * 1024 * 1024) { "音源宿主参数总量超限" }
    if (name == "__crypto_get_random_values_hex") require((args.firstOrNull() as? Number)?.toLong() in 0L..65_536L) { "随机数据长度超限" }
    if (name == "__crypto_pbkdf2_hex") {
      require((args.getOrNull(2) as? Number)?.toLong() in 1L..10_000L) { "PBKDF2 迭代超限" }
      require((args.getOrNull(3) as? Number)?.toLong() in 8L..512L) { "PBKDF2 输出超限" }
    }
    if (name == "__music_rsa") require(strings.getOrElse(1) { "" }.length <= 8192 && strings.firstOrNull().orEmpty().length <= 1024) { "RSA 输入超限" }
    if (name in listOf("__crypto_sign_hex", "__crypto_verify_hex")) require(strings.getOrElse(1) { "" }.length <= 16_384) { "密钥输入超限" }
  }
}
