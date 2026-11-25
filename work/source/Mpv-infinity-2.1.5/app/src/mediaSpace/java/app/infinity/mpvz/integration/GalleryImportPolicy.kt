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
}
