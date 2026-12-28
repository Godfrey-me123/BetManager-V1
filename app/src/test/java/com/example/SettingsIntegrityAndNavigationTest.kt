package com.example

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.BetManagerDatabase
import com.example.data.local.BetManagerRepository
import com.example.data.model.AfterLossMode
import com.example.data.model.BettingMode
import com.example.data.model.StrategyConfig
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class SettingsIntegrityAndNavigationTest {

    private lateinit var context: Context
    private lateinit var database: BetManagerDatabase
    private lateinit var repository: BetManagerRepository

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        database = Room.inMemoryDatabaseBuilder(context, BetManagerDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        repository = BetManagerRepository(context, database.betManagerDao())
    }

    @After
    fun tearDown() {
        database.close()
    }

    @Test
    fun testEditableSettingsPersistenceAndReadBack() = runBlocking {
        repository.ensureInitialized()
        val customConfig = StrategyConfig(
            baseStake = 45.0,
            addAmount = 15.0,
            stopAfterLosses = 5,
            cashOutTarget = 2.5,
            afterLoss = AfterLossMode.DOUBLE,
            bettingMode = BettingMode.USE_STRATEGY_RULES,
            dailyLossLimit = 1000.0,
            scanHeartbeatMs = 800L
        )

        repository.saveConfig(customConfig)
        val readBack = repository.getConfig()

        assertEquals(45.0, readBack.baseStake, 0.001)
        assertEquals(15.0, readBack.addAmount, 0.001)
        assertEquals(5, readBack.stopAfterLosses)
        assertEquals(2.5, readBack.cashOutTarget, 0.001)
        assertEquals(AfterLossMode.DOUBLE, readBack.afterLoss)
        assertEquals(1000.0, readBack.dailyLossLimit, 0.001)
        assertEquals(800L, readBack.scanHeartbeatMs)
    }

    @Test
    fun testDefaultsInitializeMissingWithoutOverwritingCustom() = runBlocking {
        repository.ensureInitialized()
        val initial = repository.getConfig()
        val modified = initial.copy(baseStake = 75.0)
        repository.saveConfig(modified)

        repository.ensureInitialized()
        val afterReinit = repository.getConfig()
        assertEquals(75.0, afterReinit.baseStake, 0.001)
    }
}
