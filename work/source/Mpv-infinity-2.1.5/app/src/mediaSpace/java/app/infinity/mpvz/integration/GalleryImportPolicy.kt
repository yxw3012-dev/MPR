package app.infinity.mpvz.integration

internal object GalleryImportPolicy {
  enum class Migration { KEEP, COPY, HIDE }
  enum class Operation { IMPORT, MOVE, DELETE, RESTORE }
  fun migration(owned:Boolean,key:String,uri:String,explicitDocuments:Set<String>):Migration=when {
    owned->Migration.KEEP
    key.startsWith("import:")->Migration.COPY
    uri in explicitDocuments&&!uri.startsWith("content://media/")->Migration.COPY
    else->Migration.HIDE
  }
  fun mayDeleteOriginal(operation:Operation,confirmed:Boolean)=operation==Operation.IMPORT&&confirmed

  /** A URI is a locator, not a content identity. All three digests must be known and equal. */
  fun hasVerifiedCopy(recordedDigest:String?,managedDigest:String?,currentSourceDigest:String?):Boolean =
    !recordedDigest.isNullOrBlank() && recordedDigest==managedDigest && recordedDigest==currentSourceDigest

  /** Older journals did not record whether deletion followed restore. Keep surviving bytes. */
  fun mayCompletePendingDeletion(mode:String,managedExists:Boolean,restoreIntegrityVerified:Boolean):Boolean =
    !managedExists || mode==Operation.DELETE.name || (mode==Operation.RESTORE.name && restoreIntegrityVerified)
}
