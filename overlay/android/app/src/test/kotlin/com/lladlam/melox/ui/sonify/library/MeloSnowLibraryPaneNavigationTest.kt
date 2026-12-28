package com.lladlam.melox.ui.sonify.library

import org.junit.Assert.assertEquals
import org.junit.Test

class MeloSnowLibraryPaneNavigationTest {
    private val hub = SonifyLibraryRoute.Hub
    private val artists = SonifyLibraryRoute.OnlineArtists
    private val artist = SonifyLibraryRoute.Artist(SonifyArtistTarget("Synthetic A"))
    private val otherArtist = SonifyLibraryRoute.Artist(SonifyArtistTarget("Synthetic B"))
    private val album = SonifyLibraryRoute.Album(SonifyAlbumTarget("Synthetic LP", "Synthetic A", null))
    private val songs = SonifyLibraryRoute.Songs("Local songs", emptyList(), "Empty")

    @Test
    fun nestedDetailKeepsTheBrowsingPageInPrimaryPane() {
        val stack = mutableListOf<SonifyLibraryRoute>(hub, artists)
        stack.pushLibraryRoute(artist, split = true, fromDetail = false)
        stack.pushLibraryRoute(album, split = true, fromDetail = true)
        assertEquals(artists, stack[stack.tabletPrimaryIndex()])
        assertEquals(album, stack.last())
        stack.popLibraryRoute(split = true, fromDetail = true)
        assertEquals(artist, stack.last())
        stack.popLibraryRoute(split = true, fromDetail = true)
        assertEquals(listOf(hub, artists), stack)
    }

    @Test
    fun newLeftSelectionReplacesOldDetailPath() {
        val stack = mutableListOf<SonifyLibraryRoute>(hub, artists, artist, album)
        stack.pushLibraryRoute(otherArtist, split = true, fromDetail = false)
        assertEquals(listOf(hub, artists, otherArtist), stack)
        stack.pushLibraryRoute(otherArtist, split = true, fromDetail = false)
        assertEquals(listOf(hub, artists, otherArtist), stack)
    }

    @Test
    fun leavingThePrimaryCategoryAlsoClosesItsDetails() {
        val stack = mutableListOf<SonifyLibraryRoute>(hub, artists, artist, album)
        stack.popLibraryRoute(split = true, fromDetail = false)
        assertEquals(listOf(hub), stack)
        stack.popLibraryRoute(split = true, fromDetail = false)
        assertEquals(listOf(hub), stack)
    }

    @Test
    fun directHubDetailCanBeDismissedWithoutNavigatingAwayFromHub() {
        val stack = mutableListOf<SonifyLibraryRoute>(hub)
        stack.pushLibraryRoute(songs, split = true, fromDetail = false)
        assertEquals(hub, stack[stack.tabletPrimaryIndex()])
        stack.dismissTabletDetails()
        assertEquals(listOf(hub), stack)
    }

    @Test
    fun singlePaneKeepsSequentialNavigation() {
        val stack = mutableListOf<SonifyLibraryRoute>(hub, artists)
        stack.pushLibraryRoute(artist, split = false, fromDetail = false)
        stack.pushLibraryRoute(album, split = false, fromDetail = false)
        stack.pushLibraryRoute(album, split = false, fromDetail = false)
        assertEquals(listOf(hub, artists, artist, album, album), stack)
        stack.popLibraryRoute(split = false, fromDetail = false)
        stack.popLibraryRoute(split = false, fromDetail = false)
        assertEquals(listOf(hub, artists, artist), stack)
    }
}
