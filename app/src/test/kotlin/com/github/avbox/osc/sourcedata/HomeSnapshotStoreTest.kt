package com.github.avbox.osc.sourcedata

import com.github.avbox.osc.bean.AbsSortXml
import com.github.avbox.osc.bean.AbsXml
import com.github.avbox.osc.bean.Movie
import com.github.avbox.osc.bean.MovieSort
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test

class HomeSnapshotStoreTest {

    private fun video(id: String, name: String): Movie.Video {
        val v = Movie.Video()
        v.id = id
        v.name = name
        v.sourceKey = "源A"
        return v
    }

    @Test
    fun encodeDecodePreservesSortAndPages() {
        val sorts = MovieSort()
        sorts.sortList = ArrayList()
        val s1 = MovieSort.SortData("tv", "电视剧")
        s1.filters = ArrayList()
        s1.filters.add(MovieSort.SortFilter().apply {
            key = "area"
            name = "地区"
            values = LinkedHashMap<String, String>().apply { put("cn", "中国") }
        })
        sorts.sortList?.add(s1)
        val sort = AbsSortXml()
        sort.sourceKey = "源A"
        sort.classes = sorts
        sort.videoList = mutableListOf(video("1", "剧一"), video("2", "剧二"))

        val page = AbsXml()
        val movie = Movie()
        movie.page = 1
        movie.pagecount = 9
        movie.videoList = mutableListOf(video("11", "分集一"))
        page.movie = movie

        val snapshot = HomeSnapshot().apply {
            version = 1
            savedAt = 1234L
            sourceKey = "源A"
            this.sort = sort
            pages = hashMapOf("tv" to page)
        }

        val decoded = HomeSnapshotStore.decode(HomeSnapshotStore.encode(snapshot))
        assertNotNull(decoded)
        assertEquals(1, decoded?.version)
        assertEquals("源A", decoded?.sourceKey)
        assertEquals("电视剧", decoded?.sort?.classes?.sortList?.get(0)?.name)
        assertEquals("地区", decoded?.sort?.classes?.sortList?.get(0)?.filters?.get(0)?.name)
        assertEquals("剧二", decoded?.sort?.videoList?.get(1)?.name)
        assertEquals("源A", decoded?.sort?.videoList?.get(0)?.sourceKey)
        assertEquals(9, decoded?.pages?.get("tv")?.movie?.pagecount)
        assertEquals("分集一", decoded?.pages?.get("tv")?.movie?.videoList?.get(0)?.name)
    }
}
