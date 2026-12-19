/* SPDX-License-Identifier: AGPL-3.0-or-later */
package app.infinity.mpvz.music

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class OriginalDirectCatalogTest {
    private val title = "独立标题"
    private val album = "录音室专辑"
    private val wy = OTrack("99222222",title,"甲/乙",album,194.3,"original",listOf("甲","乙"))
    private val qq = OTrack("00FixtureMid1",title,"乙/甲",album,194.0,billedArtists=listOf("乙","甲"))
    private val hint = OHint(qq.id,title,"乙/甲")
    private val exact = OriginalEvidence(title,wy=listOf(wy),qq=listOf(qq),primary=listOf(hint),
        directCatalog=ODirectCatalog(true))

    @Test fun affirmativeOriginalAndUniqueIndependentRecordingAreDifferentRequirements() {
        assertEquals(ODecision(qq.id,wy.id,"official_flag_and_cross_detail"),OriginalRules.directOriginal(exact))
        assertNull(OriginalRules.directOriginal(exact.copy(wy=listOf(wy.copy(role="")))))
        assertNull(OriginalRules.directOriginal(exact.copy(qq=listOf(qq.copy(album="重录版")))))
        assertNull(OriginalRules.directOriginal(exact.copy(qq=listOf(qq.copy(seconds=196.31)))))
        assertNull(OriginalRules.directOriginal(exact.copy(qq=listOf(qq.copy(billedArtists=listOf("甲"))))))
    }

    @Test fun incompleteTransportAndUnverifiedLocalizedAliasesAbstain() {
        val another=OHint("00FixtureMid2",title,"乙/甲")
        assertNull(OriginalRules.directOriginal(exact.copy(directCatalog=null)))
        assertNull(OriginalRules.directOriginal(exact.copy(directCatalog=ODirectCatalog(false))))
        assertNull(OriginalRules.directOriginal(exact.copy(primary=listOf(hint,another))))
        assertNull(OriginalRules.directOriginal(exact.copy(qq=listOf(qq.copy(title="Localized alternate title")))))
        assertNull(OriginalRules.directOriginal(exact.copy(qq=listOf(qq.copy(billedArtists=emptyList())))))
    }

    @Test fun anExplicitCoverMayNotWinAndAnUnlabeledHomonymPreventsTheNewFallback() {
        val other=qq.copy(id="00FixtureMid2",artist="丙",billedArtists=listOf("丙"),album="同名专辑")
        val search=exact.copy(qq=listOf(qq,other),primary=listOf(OHint(other.id,title,"丙"),hint))
        assertNull(OriginalRules.directOriginal(search))
        val labeled=search.copy(qq=listOf(qq,other.copy(title="${title}（翻唱）")))
        assertEquals(qq.id,OriginalRules.directOriginal(labeled)?.qqId)
        assertEquals(qq.id, OriginalRules.directOriginal(labeled.copy(qq=labeled.qq.reversed(),primary=labeled.primary.reversed()))?.qqId)
        val duplicate=qq.copy(id=other.id)
        assertNull(OriginalRules.directOriginal(search.copy(qq=listOf(qq,duplicate))))
    }

    @Test fun unresolvedLinkedAlternateTitleAndMultipleSameBillingOfficialIdsStayAmbiguous() {
        val second=qq.copy(id="00FixtureMid2",title="独立标题 (Island of Stars)",artist="另一个人",
            billedArtists=listOf("另一个人"))
        val hinted=exact.copy(qq=listOf(second,qq),primary=listOf(OHint(second.id,title,"另一个人"),hint))
        assertNull(OriginalRules.directOriginal(hinted))
        assertNull(OriginalRules.directOriginal(hinted.copy(qq=listOf(qq,second.copy(title="一个无关标题（现场）")))))
        assertNull(OriginalRules.directOriginal(hinted.copy(qq=listOf(qq,second.copy(title="独立标题（英文版）")))))
        val explicitCover=hinted.copy(qq=listOf(qq,second.copy(title="独立标题（翻唱）")))
        assertEquals(qq.id,OriginalRules.directOriginal(explicitCover)?.qqId)
        assertNull(OriginalRules.directOriginal(exact.copy(wy=listOf(wy,wy.copy(id="99110233",album="另一张原版专辑")))))
    }

    @Test fun matchingCoverAndAcousticAlbumsCannotBecomeAnOriginalByAgreementAlone() {
        for (label in listOf("Cover","Acoustic","Radio Edit","不插电")) {
            val versioned=album+" ("+label+")"
            assertNull(label,OriginalRules.directOriginal(exact.copy(wy=listOf(wy.copy(album=versioned)),
                qq=listOf(qq.copy(album=versioned)))))
        }
        // An ordinary word in a title is not an explicit version annotation.
        val literal="Cover Art"
        assertEquals(qq.id,OriginalRules.directOriginal(exact.copy(title=literal,
            wy=listOf(wy.copy(title=literal)),qq=listOf(qq.copy(title=literal)),
            primary=listOf(hint.copy(title=literal))))?.qqId)
    }

    @Test fun exactOrAssociatedOfficialConflictsCannotBeResolvedByReciprocalTagsAlone() = runBlocking<Unit> {
        val other=wy.copy(id="99881111",artist="丙",billedArtists=listOf("丙"))
        val cover=OTrack("00FixtureMid2",title,"丁","单曲",193.0,billedArtists=listOf("丁"))
        val conflict=exact.copy(qq=listOf(qq,cover),edges=listOf(OEdge(cover.id,qq.id,11), OEdge(qq.id,cover.id,4)))
        assertNull(OriginalRules.directOriginal(conflict.copy(wy=listOf(wy,other))))
        assertNull(OriginalRules.resolve(conflict.copy(wy=listOf(wy,other))))
        assertNull(OriginalRules.resolve(conflict.copy(directCatalog=ODirectCatalog(true,
            relatedOfficialOrigins=listOf(other.copy(title="${title}（其他作品）"))))))
    }
}
