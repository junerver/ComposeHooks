package xyz.junerver.compose.hooks.utils

import kotlin.reflect.KClass
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized

/*
  Description:
  Author: Junerver
  Date: 2024/8/5-8:39
  Email: junerver@gmail.com
  Version: v1.0

  Update: 2026/11/09
  Description: 加锁保护订阅表；自定义持久化后端可能在 IO 线程 notify，
  与主线程的注册/注销并发时无锁的 mutableMap/mutableList 会有 CME 或丢订阅风险。
*/
object HooksEventManager {
    private val lock = SynchronizedObject()
    private val subscriberMap = mutableMapOf<KClass<*>, MutableList<(Any) -> Unit>>()
    private val aliasSubscriberMap =
        mutableMapOf<String, MutableList<(Any?) -> Unit>>()

    @Suppress("UNCHECKED_CAST")
    @PublishedApi
    internal fun <T : Any> register(clazz: KClass<*>, subscriber: (T) -> Unit): () -> Unit {
        val erasedSubscriber = subscriber as (Any) -> Unit
        synchronized(lock) {
            subscriberMap.getOrPut(clazz) { mutableListOf() }.add(erasedSubscriber)
        }
        return {
            synchronized(lock) {
                subscriberMap[clazz]?.let { subscribers ->
                    subscribers.remove(erasedSubscriber)
                    if (subscribers.isEmpty()) subscriberMap.remove(clazz)
                }
            }
        }
    }

    @Suppress("UNCHECKED_CAST")
    @PublishedApi
    internal fun <T> post(event: T & Any, clazz: KClass<*>) {
        // 锁内只做快照，回调在锁外执行，避免回调中再注册/注销造成死锁
        val subscribers = synchronized(lock) { subscriberMap[clazz]?.toList() }
        subscribers?.forEach { (it as (T) -> Unit).invoke(event) }
    }

    @Suppress("UNCHECKED_CAST")
    internal fun <T> register(alias: String, subscriber: (T) -> Unit): () -> Unit {
        val erasedSubscriber = subscriber as (Any?) -> Unit
        synchronized(lock) {
            aliasSubscriberMap.getOrPut(alias) { mutableListOf() }.add(erasedSubscriber)
        }
        return {
            synchronized(lock) {
                aliasSubscriberMap[alias]?.let { subscribers ->
                    subscribers.remove(erasedSubscriber)
                    if (subscribers.isEmpty()) aliasSubscriberMap.remove(alias)
                }
            }
        }
    }

    internal fun <T> post(alias: String, event: T) {
        val subscribers = synchronized(lock) { aliasSubscriberMap[alias]?.toList() }
        subscribers?.forEach { (it as (T?) -> Unit).invoke(event) }
    }

    inline fun <reified T : Any> register(noinline subscriber: (T) -> Unit): () -> Unit = register(T::class, subscriber)

    inline fun <reified T : Any> post(event: T) = post(event, T::class)
}
