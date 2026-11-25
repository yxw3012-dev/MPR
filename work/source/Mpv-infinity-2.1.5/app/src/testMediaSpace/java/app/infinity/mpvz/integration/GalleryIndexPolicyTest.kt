package app.infinity.mpvz.integration

import org.junit.Assert.*
import org.junit.Test

class GalleryIndexPolicyTest {
  private data class Row(val uri:String,val id:Int=-1,val visible:Boolean=true,val name:String=uri)
  private fun merge(old:List<Row>,incoming:List<Row>,replace:Boolean=true)=GalleryIndexPolicy.merge(old,incoming,replace,{it.uri},{it.copy(visible=false)},{row,id->row.copy(id=id)})
  @Test fun scanReorderingKeepsSavedHandles(){val old=merge(emptyList(),listOf(Row("a"),Row("b")));val rows=merge(old,listOf(Row("b"),Row("a")));assertEquals(old,rows)}
  @Test fun revokedAccessDoesNotReuseOrEraseHandles(){val old=merge(emptyList(),listOf(Row("a"),Row("b")));val rows=merge(old,listOf(Row("c")));assertEquals(listOf("a","b","c"),rows.map{it.uri});assertFalse(rows[0].visible);assertEquals(2,rows[2].id)}
  @Test fun grantedAgainRestoresTheSameMembership(){val hidden=merge(merge(emptyList(),listOf(Row("a"))),emptyList());val rows=merge(hidden,listOf(Row("a")));assertEquals(0,rows.single().id);assertTrue(rows.single().visible)}
  @Test fun importsKeepUnrelatedDeviceFiles(){val old=merge(emptyList(),listOf(Row("a")));assertTrue(merge(old,listOf(Row("b")),false)[0].visible)}
  @Test fun repeatedImportsCannotDuplicateIds(){val rows=merge(emptyList(),listOf(Row("a"),Row("a"),Row("b")),false);assertEquals(listOf(0,1),rows.map{it.id})}
  @Test fun renamedFileUpdatesMetadataWithoutChangingMembership(){val old=merge(emptyList(),listOf(Row("a")));val rows=merge(old,listOf(Row("a",name="new")));assertEquals(0,rows.single().id);assertEquals("new",rows.single().name)}
}
