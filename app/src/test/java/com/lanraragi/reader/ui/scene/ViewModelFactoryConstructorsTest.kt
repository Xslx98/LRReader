package com.lanraragi.reader.ui.scene

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import com.lanraragi.reader.ui.scene.gallery.list.GalleryListViewModel
import com.lanraragi.reader.ui.scene.tankdetail.TankMembersViewModel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.lang.reflect.Modifier
import java.util.zip.ZipFile

/**
 * The scenes create their ViewModels with the default factory, which looks
 * the constructor up by reflection: a dependency without a default, or a
 * `SavedStateHandle` ViewModel without `@JvmOverloads`, compiles and then
 * crashes when the screen opens (or silently stops saving its state).
 *
 * The ViewModels are found in the compiled app classes, so a new one is
 * checked without anyone adding it to a list here.
 */
class ViewModelFactoryConstructorsTest {

    /** Every concrete ViewModel class in the app's own classes (a jar, or a class directory). */
    private fun viewModels(): List<Class<*>> {
        val root = File(GalleryListViewModel::class.java.protectionDomain.codeSource.location.toURI())
        val entries = if (root.isDirectory) {
            root.walkTopDown().map { it.relativeTo(root).invariantSeparatorsPath }.toList()
        } else {
            ZipFile(root).use { zip -> zip.entries().asSequence().map { it.name }.toList() }
        }
        return entries
            .filter { it.endsWith("ViewModel.class") }
            .map { Class.forName(it.removeSuffix(".class").replace('/', '.')) }
            .filter { ViewModel::class.java.isAssignableFrom(it) && !Modifier.isAbstract(it.modifiers) }
    }

    @Test
    fun `the default factory can create every screen's ViewModel`() {
        val all = viewModels()
        // The scan sees both kinds, or it proves nothing.
        assertTrue("the scan found $all", all.containsAll(listOf(GalleryListViewModel::class.java, TankMembersViewModel::class.java)))

        val missing = all.filter { vm ->
            val savesState = vm.constructors.any { SavedStateHandle::class.java in it.parameterTypes }
            val wanted: Array<Class<*>> = if (savesState) arrayOf(SavedStateHandle::class.java) else emptyArray()
            vm.constructors.none { it.parameterTypes.contentEquals(wanted) }
        }

        assertEquals(emptyList<Class<*>>(), missing)
    }
}
