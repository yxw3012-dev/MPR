package app.infinity.mpvz.integration
import org.junit.Test
import org.junit.Assert.*
class GalleryImportPolicyTest {
  @Test fun fullPhotoPermissionDoesNotMakeDeviceMediaImported(){assertEquals(GalleryImportPolicy.Migration.HIDE,GalleryImportPolicy.migration(false,"external:12","content://media/external/images/media/12",emptySet()))}
  @Test fun verifiedOwnedMediaSurvivesMigration(){assertEquals(GalleryImportPolicy.Migration.KEEP,GalleryImportPolicy.migration(true,"external:12","file:///managed/photo.jpg",emptySet()))}
  @Test fun explicitLegacyDocumentIsCopiedBeforeDisplay(){val uri="content://com.android.providers.media.documents/document/image:12";assertEquals(GalleryImportPolicy.Migration.COPY,GalleryImportPolicy.migration(false,"external:12",uri,setOf(uri)))}
  @Test fun unprovenDocumentIsHidden(){assertEquals(GalleryImportPolicy.Migration.HIDE,GalleryImportPolicy.migration(false,"external:13","content://provider/unselected",emptySet()))}
  @Test fun interruptedExplicitImportCanBeRecovered(){assertEquals(GalleryImportPolicy.Migration.COPY,GalleryImportPolicy.migration(false,"import:chosen","content://media/external/video/media/3",emptySet()))}
  @Test fun onlyConfirmedImportMayDeleteOriginal(){for(operation in GalleryImportPolicy.Operation.entries){assertFalse(GalleryImportPolicy.mayDeleteOriginal(operation,false));assertEquals(operation==GalleryImportPolicy.Operation.IMPORT,GalleryImportPolicy.mayDeleteOriginal(operation,true))}}
}
