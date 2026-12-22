package de.kumpelfunk.core.store

import de.kumpelfunk.core.content.Content

open class InMemoryKumpelfunkStore : KumpelfunkStore() {
    private data class State(
        val values: Map<Pair<Kind, String>, ByteArray> = emptyMap(),
        val contacts: Map<String, Contact> = emptyMap(),
        val messages: List<StoredMessage> = emptyList(),
        val outbox: List<OutboxItem> = emptyList(),
    )

    private var state = State()

    @Synchronized
    override fun <T> transaction(block: () -> T): T {
        val before = state
        try {
            return block()
        } catch (e: Throwable) {
            state = before
            throw e
        }
    }

    override fun get(kind: Kind, key: String) = state.values[kind to key]
    override fun put(kind: Kind, key: String, value: ByteArray) {
        state = state.copy(values = state.values + ((kind to key) to value))
    }
    override fun remove(kind: Kind, key: String) {
        state = state.copy(values = state.values - (kind to key))
    }
    override fun all(kind: Kind) = state.values.filterKeys { it.first == kind }.mapKeys { it.key.second }

    override fun contact(username: String) = state.contacts[username]
    override fun saveContact(contact: Contact) {
        state = state.copy(contacts = state.contacts + (contact.username to contact))
    }

    private fun same(a: StoredMessage, b: StoredMessage) = a.id == b.id && a.chat == b.chat && a.outgoing == b.outgoing

    override fun saveMessage(message: StoredMessage) {
        val exists = state.messages.any { same(it, message) }
        state = state.copy(
            messages = if (exists) state.messages.map { if (same(it, message)) message else it }
            else state.messages + message,
        )
    }
    override fun setState(id: String, state: MessageState) {
        this.state = this.state.copy(
            messages = this.state.messages.map { if (it.outgoing && it.id == id) it.copy(state = state) else it },
        )
    }
    override fun hasIncoming(from: String, id: String) =
        state.messages.any { !it.outgoing && it.chat == from && it.id == id }
    override fun messages(chat: String) = state.messages.filter { it.chat == chat && it.content !is Content.Reaction }
    override fun reactions(chat: String) = state.messages.filter { it.chat == chat && it.content is Content.Reaction }
    override fun outgoing(id: String) = state.messages.firstOrNull { it.outgoing && it.id == id }

    override fun deleteMessages(chat: String) {
        state = state.copy(
            messages = state.messages.filter { it.chat != chat }, outbox = state.outbox.filter { it.chat != chat },
        )
    }
    override fun deleteMessage(message: StoredMessage) {
        val gone = state.messages.filter {
            same(it, message) || it.chat == message.chat && (it.content as? Content.Reaction)?.target == message.id
        }
        val waiting = gone.filter { it.outgoing && it.content is Content.Reaction }.map { it.id }
        state = state.copy(messages = state.messages - gone.toSet(), outbox = state.outbox.filter { it.messageId !in waiting })
    }
    override fun expired(now: Long) = state.messages.filter { it.expiresAt != null && it.expiresAt <= now }
    override fun wipe() { state = State() }

    override fun outbox() = state.outbox
    override fun putOutbox(item: OutboxItem) {
        val exists = state.outbox.any { it.messageId == item.messageId }
        state = state.copy(
            outbox = if (exists) state.outbox.map { if (it.messageId == item.messageId) item else it }
            else state.outbox + item,
        )
    }
    override fun removeOutbox(messageId: String) {
        state = state.copy(outbox = state.outbox.filter { it.messageId != messageId })
    }
}
