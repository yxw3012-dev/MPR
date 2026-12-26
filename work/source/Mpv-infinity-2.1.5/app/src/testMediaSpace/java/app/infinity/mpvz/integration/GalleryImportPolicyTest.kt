package app.infinity.mpvz.integration
import org.junit.Test
import org.junit.Assert.*
class GalleryImportPolicyTest {
  @Test fun fullPhotoPermissionDoesNotMakeDeviceMediaImported(){assertEquals(GalleryImportPolicy.Migration.HIDE,GalleryImportPolicy.migration(false,"external:12","content://media/external/images/media/12",emptySet()))}
  @Test fun verifiedOwnedMediaSurvivesMigration(){assertEquals(GalleryImportPolicy.Migration.KEEP,GalleryImportPolicy.migration(true,"external:12","file:///managed/photo.jpg",emptySet()))}
  @Test fun explicitLegacyDocumentIsCopiedBeforeDisplay(){val uri="content://com.android.providers.media.documents/document/image:12";assertEquals(GalleryImportPolicy.Migration.COPY,GalleryImportPolicy.migration(false,"external:12",uri,setOf(uri)))}
  @Test fun unprovenDocumentIsHidden(){assertEquals(GalleryImportPolicy.Migration.HIDE,GalleryImportPolicy.migration(false,"external:13","content://provider/unselected",emptySet()))}
  @Test fun interruptedExplicitImportCanBeRecovered(){assertEquals(GalleryImportPolicy.Migration.COPY,GalleryImportPolicy.migration(false,"import:chosen","content://media/external/video/media/3",emptySet()))}
  @Test fun changedBytesAtSameUriCannotReuseOldCopyOrDeleteNewOriginal(){
    assertFalse(GalleryImportPolicy.hasVerifiedCopy("hash-A","hash-A","hash-B"))
    assertTrue(GalleryImportPolicy.hasVerifiedCopy("hash-B","hash-B","hash-B"))
  }
  @Test fun missingOrCorruptManagedCopyCannotAuthorizeOriginalDeletion(){
    assertFalse(GalleryImportPolicy.hasVerifiedCopy("hash-A",null,"hash-A"))
    assertFalse(GalleryImportPolicy.hasVerifiedCopy("hash-A","hash-corrupt","hash-A"))
    assertFalse(GalleryImportPolicy.hasVerifiedCopy("hash-A","hash-A",null))
    assertFalse(GalleryImportPolicy.hasVerifiedCopy("","",""))
    assertFalse(GalleryImportPolicy.hasVerifiedCopy(null,null,null))
  }
  @Test fun interruptedRestoreMustRevalidateItsDestinationBeforeCompletingDeletion(){
    assertFalse(GalleryImportPolicy.mayCompletePendingDeletion(GalleryImportPolicy.Operation.RESTORE.name,true,false))
    assertTrue(GalleryImportPolicy.mayCompletePendingDeletion(GalleryImportPolicy.Operation.RESTORE.name,true,true))
    assertFalse(GalleryImportPolicy.mayCompletePendingDeletion("",true,false))
    assertTrue(GalleryImportPolicy.mayCompletePendingDeletion(GalleryImportPolicy.Operation.DELETE.name,true,false))
    assertTrue(GalleryImportPolicy.mayCompletePendingDeletion("",false,false))
  }
  @Test fun onlyConfirmedImportMayDeleteOriginal(){for(operation in GalleryImportPolicy.Operation.entries){assertFalse(GalleryImportPolicy.mayDeleteOriginal(operation,false));assertEquals(operation==GalleryImportPolicy.Operation.IMPORT,GalleryImportPolicy.mayDeleteOriginal(operation,true))}}
}
