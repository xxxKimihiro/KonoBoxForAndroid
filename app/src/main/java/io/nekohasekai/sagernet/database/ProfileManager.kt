package io.nekohasekai.sagernet.database

import android.database.sqlite.SQLiteCantOpenDatabaseException
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.aidl.TrafficData
import io.nekohasekai.sagernet.fmt.AbstractBean
import io.nekohasekai.sagernet.ktx.Logs
import io.nekohasekai.sagernet.ktx.app
import io.nekohasekai.sagernet.ktx.applyDefaultValues
import java.io.IOException
import java.sql.SQLException


object ProfileManager {

    interface Listener {
        suspend fun onAdd(profile: ProxyEntity)
        suspend fun onUpdated(data: TrafficData)
        suspend fun onUpdated(profile: ProxyEntity, noTraffic: Boolean)
        suspend fun onRemoved(groupId: Long, profileId: Long)
    }

    interface RuleListener {
        suspend fun onAdd(rule: RuleEntity)
        suspend fun onUpdated(rule: RuleEntity)
        suspend fun onRemoved(ruleId: Long)
        suspend fun onCleared()
    }

    private val listeners = ArrayList<Listener>()
    private val ruleListeners = ArrayList<RuleListener>()

    suspend fun iterator(what: suspend Listener.() -> Unit) {
        synchronized(listeners) {
            listeners.toList()
        }.forEach { listener ->
            what(listener)
        }
    }

    suspend fun ruleIterator(what: suspend RuleListener.() -> Unit) {
        val ruleListeners = synchronized(ruleListeners) {
            ruleListeners.toList()
        }
        for (listener in ruleListeners) {
            what(listener)
        }
    }

    fun addListener(listener: Listener) {
        synchronized(listeners) {
            listeners.add(listener)
        }
    }

    fun removeListener(listener: Listener) {
        synchronized(listeners) {
            listeners.remove(listener)
        }
    }

    fun addListener(listener: RuleListener) {
        synchronized(ruleListeners) {
            ruleListeners.add(listener)
        }
    }

    fun removeListener(listener: RuleListener) {
        synchronized(ruleListeners) {
            ruleListeners.remove(listener)
        }
    }

    suspend fun createProfile(groupId: Long, bean: AbstractBean): ProxyEntity {
        bean.applyDefaultValues()

        val profile = ProxyEntity(groupId = groupId).apply {
            id = 0
            putBean(bean)
            userOrder = SagerDatabase.proxyDao.nextOrder(groupId) ?: 1
        }
        profile.id = SagerDatabase.proxyDao.addProxy(profile)
        iterator { onAdd(profile) }
        return profile
    }

    suspend fun updateProfile(profile: ProxyEntity) {
        SagerDatabase.proxyDao.updateProxy(profile)
        iterator { onUpdated(profile, false) }
    }

    suspend fun updateProfile(profiles: List<ProxyEntity>) {
        SagerDatabase.proxyDao.updateProxy(profiles)
        profiles.forEach {
            iterator { onUpdated(it, false) }
        }
    }

    suspend fun deleteProfile2(groupId: Long, profileId: Long) {
        if (SagerDatabase.proxyDao.deleteById(profileId) == 0) return
        if (DataStore.selectedProxy == profileId) {
            DataStore.selectedProxy = 0L
        }
    }

    suspend fun deleteProfile(groupId: Long, profileId: Long) {
        if (SagerDatabase.proxyDao.deleteById(profileId) == 0) return
        if (DataStore.selectedProxy == profileId) {
            DataStore.selectedProxy = 0L
        }
        iterator { onRemoved(groupId, profileId) }
        if (SagerDatabase.proxyDao.countByGroup(groupId) > 1) {
            GroupManager.rearrange(groupId)
        }
    }

    fun getProfile(profileId: Long): ProxyEntity? {
        if (profileId == 0L) return null
        return try {
            SagerDatabase.proxyDao.getById(profileId)
        } catch (ex: SQLiteCantOpenDatabaseException) {
            throw IOException(ex)
        } catch (ex: SQLException) {
            Logs.w(ex)
            null
        }
    }

    fun getProfiles(profileIds: List<Long>): List<ProxyEntity> {
        if (profileIds.isEmpty()) return listOf()
        return try {
            SagerDatabase.proxyDao.getEntities(profileIds)
        } catch (ex: SQLiteCantOpenDatabaseException) {
            throw IOException(ex)
        } catch (ex: SQLException) {
            Logs.w(ex)
            listOf()
        }
    }

    // postUpdate: post to listeners, don't change the DB

    suspend fun postUpdate(profileId: Long, noTraffic: Boolean = false) {
        postUpdate(getProfile(profileId) ?: return, noTraffic)
    }

    suspend fun postUpdate(profile: ProxyEntity, noTraffic: Boolean = false) {
        iterator { onUpdated(profile, noTraffic) }
    }

    suspend fun postUpdate(data: TrafficData) {
        iterator { onUpdated(data) }
    }

    suspend fun createRule(rule: RuleEntity, post: Boolean = true): RuleEntity {
        rule.userOrder = SagerDatabase.rulesDao.nextOrder() ?: 1
        rule.id = SagerDatabase.rulesDao.createRule(rule)
        if (post) {
            ruleIterator { onAdd(rule) }
        }
        return rule
    }

    suspend fun updateRule(rule: RuleEntity) {
        SagerDatabase.rulesDao.updateRule(rule)
        ruleIterator { onUpdated(rule) }
    }

    suspend fun deleteRule(ruleId: Long) {
        SagerDatabase.rulesDao.deleteById(ruleId)
        ruleIterator { onRemoved(ruleId) }
    }

    suspend fun deleteRules(rules: List<RuleEntity>) {
        SagerDatabase.rulesDao.deleteRules(rules)
        ruleIterator {
            rules.forEach {
                onRemoved(it.id)
            }
        }
    }

    // First-create / route-reset defaults. Match order is create order.
    // Intent from OpenWrt OpenClash policy: reject Windows location, proxy
    // Google/Cursor/YouTube/X/Steam/OpenAI/GitHub/Telegram, direct dingdan
    // (except relay), LAN and CN. Named Clash groups all map to proxy here.
    private suspend fun seedDefaultRoutePolicy() {
        suspend fun add(
            name: String,
            domains: String = "",
            ip: String = "",
            port: String = "",
            network: String = "",
            outbound: Long,
        ) {
            createRule(
                RuleEntity(
                    name = name,
                    domains = domains,
                    ip = ip,
                    port = port,
                    network = network,
                    outbound = outbound,
                    enabled = true,
                ),
                post = false,
            )
        }

        add(
            name = app.getString(R.string.route_policy_windows_location),
            domains = "location.live.net",
            outbound = -2,
        )
        add(
            name = app.getString(R.string.route_policy_virtualearth),
            domains = "virtualearth.net",
            outbound = 0,
        )
        add(
            name = app.getString(R.string.route_policy_chrome_variations),
            domains = "full:clientservices.googleapis.com",
            outbound = 0,
        )
        add(
            name = app.getString(R.string.route_policy_youtube_x_steam),
            domains = """
                youtube.com
                googlevideo.com
                ytimg.com
                geosite:youtube
                twitter.com
                x.com
                t.co
                twimg.com
                steampowered.com
                steamcommunity.com
                steamusercontent.com
            """.trimIndent(),
            outbound = 0,
        )
        add(
            name = app.getString(R.string.route_policy_google),
            domains = """
                googleapis.com
                google.com
                gstatic.com
                googleusercontent.com
                gmail.com
                googlemail.com
                withgoogle.com
                google.dev
                googleapis.cn
                keyword:antigravity-hub-auto-updater
                geosite:google
            """.trimIndent(),
            outbound = 0,
        )
        add(
            name = app.getString(R.string.route_policy_cursor),
            domains = """
                cursor.sh
                cursor.com
                anysphere.co
            """.trimIndent(),
            outbound = 0,
        )
        add(
            name = app.getString(R.string.route_policy_dmm),
            domains = "dmm.co.jp",
            outbound = 0,
        )
        add(
            name = app.getString(R.string.route_policy_dingdan_relay),
            domains = "full:relay.dingdanll.com",
            outbound = 0,
        )
        add(
            name = app.getString(R.string.route_policy_dingdan_direct),
            domains = """
                full:refact-pro-lb.dingdanll.com
                dingdanll.com
            """.trimIndent(),
            outbound = -1,
        )
        add(
            name = app.getString(R.string.route_policy_openai),
            domains = """
                openai.com
                chatgpt.com
                oaistatic.com
                oaiusercontent.com
                geosite:openai
            """.trimIndent(),
            outbound = 0,
        )
        add(
            name = app.getString(R.string.route_policy_lan),
            domains = "geosite:private",
            ip = "geoip:private",
            outbound = -1,
        )
        add(
            name = app.getString(R.string.route_policy_ntp),
            port = "123",
            outbound = -1,
        )
        add(
            name = app.getString(R.string.route_policy_github_telegram),
            domains = """
                geosite:github
                geosite:telegram
            """.trimIndent(),
            outbound = 0,
        )
        add(
            name = app.getString(R.string.route_policy_non_cn),
            domains = "geosite:geolocation-!cn",
            outbound = 0,
        )
        add(
            name = app.getString(R.string.route_bypass_domain, "CN"),
            domains = "geosite:cn",
            outbound = -1,
        )
        add(
            name = app.getString(R.string.route_bypass_ip, "CN"),
            ip = "geoip:cn",
            outbound = -1,
        )
    }

    suspend fun getRules(): List<RuleEntity> {
        var rules = SagerDatabase.rulesDao.allRules()
        if (rules.isEmpty() && !DataStore.rulesFirstCreate) {
            DataStore.rulesFirstCreate = true
            seedDefaultRoutePolicy()
            rules = SagerDatabase.rulesDao.allRules()
        }
        return rules
    }

}
