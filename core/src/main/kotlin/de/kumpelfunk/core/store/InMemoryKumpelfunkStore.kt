package de.kumpelfunk.core.store

import de.kumpelfunk.core.content.Content
import de.kumpelfunk.core.moments.StoredMoment
import de.kumpelfunk.core.status.StatusKeys

open class InMemoryKumpelfunkStore : KumpelfunkStore() {
    private data class State(
        val values: Map<Pair<Kind, String>, ByteArray> = emptyMap(),
        val contacts: Map<String, Contact> = emptyMap(),
        val messages: List<StoredMessage> = emptyList(),
        val targets: Map<Triple<String, Boolean, String>, String> = emptyMap(),
        val outbox: List<OutboxItem> = emptyList(),
        val groups: Map<String, Group> = emptyMap(),
        val peers: Map<Pair<String, String>, GroupPeer> = emptyMap(),
        val deliveries: Map<String, Delivery> = emptyMap(),
        val seen: Map<Pair<String, String>, Long> = emptyMap(),
        val pictures: Map<String, ByteArray> = emptyMap(),
        val status: Map<String, StatusKeys> = emptyMap(),
        val moments: Map<Pair<String, String>, StoredMoment> = emptyMap(),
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

    /** Wie im SQL-Speicher: Absender und Ziel einer Reaktion stehen mit dem ersten Speichern fest. */
    override fun saveMessage(message: StoredMessage) {
        val exists = state.messages.any { same(it, message) }
        state = state.copy(
            messages = if (exists) state.messages.map { if (same(it, message)) message.copy(sender = it.sender) else it }
            else state.messages + message,
            targets = (message.content as? Content.Reaction)?.takeIf { !exists }?.let { state.targets + (place(message) to it.target) } ?: state.targets,
        )
    }
    private fun place(message: StoredMessage) = Triple(message.chat, message.outgoing, message.id)
    private fun target(message: StoredMessage) = state.targets[place(message)]
    override fun setState(id: String, state: MessageState) {
        this.state = this.state.copy(
            messages = this.state.messages.map { if (it.outgoing && it.id == id) it.copy(state = state) else it },
        )
    }
    override fun hasIncoming(from: String, id: String) =
        state.messages.any { !it.outgoing && it.chat == from && it.id == id }
    override fun messages(chat: String) = state.messages.filter { it.chat == chat && target(it) == null }
    override fun reactions(chat: String) = state.messages.filter { it.chat == chat && target(it) != null }
    override fun hasOutgoing(chat: String) = state.messages.any { it.chat == chat && it.outgoing }
    override fun hasContacted(chat: String) = state.messages.any { it.chat == chat && it.isContact }
    override fun outgoing(id: String) = state.messages.firstOrNull { it.outgoing && it.id == id }

    override fun deleteMessages(chat: String) {
        state = state.copy(
            messages = state.messages.filter { it.chat != chat },
            targets = state.targets.filterKeys { it.first != chat },
            outbox = state.outbox.filter { it.chat != chat || delivery(it.messageId) != null },
        )
        dropDeliveries { it.chat == chat }
    }
    override fun deleteMessage(message: StoredMessage) {
        strip(message)
        val gone = state.messages.filter { same(it, message) }
        state = state.copy(messages = state.messages - gone.toSet(), targets = state.targets - gone.map(::place).toSet())
    }
    override fun strip(message: StoredMessage) {
        val gone = state.messages.filter { it.chat == message.chat && target(it) == message.id }
        // Im Einzelchat trägt der Eintrag im Postausgang die Kennung der Nachricht selbst.
        val waiting = gone.filter { it.outgoing }.map { it.id } + listOfNotNull(message.id.takeIf { message.outgoing })
        state = state.copy(
            messages = state.messages - gone.toSet(),
            targets = state.targets - gone.map(::place).toSet(),
            outbox = state.outbox.filter { it.messageId !in waiting },
        )
        dropDeliveries { it.chat == message.chat && it.messageId in waiting }
    }
    private fun dropDeliveries(which: (Delivery) -> Boolean) {
        val gone = state.deliveries.values.filter(which).map { it.envelopeId }.toSet()
        state = state.copy(deliveries = state.deliveries - gone, outbox = state.outbox.filter { it.messageId !in gone })
    }

    override fun contacts() = state.contacts.values.toList()
    override fun picture(username: String) = state.pictures[username]
    override fun savePicture(username: String, jpeg: ByteArray?) {
        state = state.copy(pictures = if (jpeg == null) state.pictures - username else state.pictures + (username to jpeg))
    }

    override fun group(id: String) = state.groups[id]
    override fun groups() = state.groups.values.toList()
    override fun saveGroup(group: Group) { state = state.copy(groups = state.groups + (group.id to group)) }
    override fun groupPeer(group: String, member: String) = state.peers[group to member]
    override fun groupPeers(group: String) = state.peers.values.filter { it.group == group }
    override fun saveGroupPeer(peer: GroupPeer) { state = state.copy(peers = state.peers + ((peer.group to peer.member) to peer)) }
    override fun deleteGroup(id: String) {
        state = state.copy(groups = state.groups - id, peers = state.peers.filterKeys { it.first != id })
    }
    override fun delivery(envelopeId: String) = state.deliveries[envelopeId]
    override fun deliveries(chat: String, messageId: String) =
        state.deliveries.values.filter { it.chat == chat && it.messageId == messageId }
    override fun saveDelivery(delivery: Delivery) {
        state = state.copy(deliveries = state.deliveries + (delivery.envelopeId to delivery))
    }
    override fun wasSeen(from: String, envelopeId: String) = (from to envelopeId) in state.seen
    override fun markSeen(from: String, envelopeId: String, now: Long) {
        state = state.copy(seen = state.seen + ((from to envelopeId) to now))
    }
    override fun forgetSeen(before: Long) {
        state = state.copy(seen = state.seen.filterValues { it >= before })
    }
    override fun forEachMessage(visit: (chat: String, outgoing: Boolean, id: String) -> Unit) =
        state.messages.forEach { visit(it.chat, it.outgoing, it.id) }
    override fun expired(now: Long) = state.messages.filter { it.expiresAt != null && it.expiresAt <= now }
    override fun wipe() { state = State() }

    override fun statusKeys(username: String) = state.status[username]
    override fun allStatusKeys() = state.status.values.sortedBy { it.username }
    override fun statusNames() = state.status.keys.sorted()
    override fun saveStatusKeys(keys: StatusKeys) { state = state.copy(status = state.status + (keys.username to keys)) }
    override fun deleteStatusKeys(username: String) { state = state.copy(status = state.status - username) }

    override fun moment(owner: String, id: String) = state.moments[owner to id]
    override fun moments() = state.moments.values.sortedBy { it.expiresAt }
    override fun saveMoment(moment: StoredMoment) { state = state.copy(moments = state.moments + ((moment.owner to moment.id) to moment)) }
    override fun deleteMoment(owner: String, id: String) { state = state.copy(moments = state.moments - (owner to id)) }

    override fun outbox() = state.outbox
    override fun outbox(messageId: String) = state.outbox.firstOrNull { it.messageId == messageId }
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
