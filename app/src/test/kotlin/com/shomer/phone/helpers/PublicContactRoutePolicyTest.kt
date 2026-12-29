package com.shomer.phone.helpers

import org.junit.Assert.*
import org.junit.Test

class PublicContactRoutePolicyTest {
    private val selected = PublicContactOwner(42, 17, "Phone", listOf("5550101", "5550102"))
    private val live = PublicContactOwner.LiveRaw(42, 17, "Phone", "local", 3, false)

    @Test fun organizationOnlyIsAnEligibleExactPublicRecordWithoutLookupKey() {
        assertTrue(selected.accepts(live, emptySet()))
        assertTrue(selected.acceptsData(hasNameOrOrganization = true, currentPhones = listOf("5550102", "5550101")))
        assertFalse(selected.acceptsData(hasNameOrOrganization = false, currentPhones = selected.phones))
    }

    @Test fun linkedSameNameRowsKeepExactRawIdentityAndNeverFallbackToAggregate() {
        val another = live.copy(rawId = 43)
        assertFalse(selected.accepts(another, emptySet()))
        assertTrue(selected.accepts(live, emptySet()))
        assertTrue(selected.soleMember(listOf(42L)))
        assertFalse(selected.soleMember(listOf(42L, 43L)))
        assertFalse(selected.soleMember(listOf(43L)))
        assertFalse(selected.soleMember(emptyList()))
    }

    @Test fun missingDeletedReassignedAndHiddenRowsAreRejected() {
        assertFalse(selected.accepts(live.copy(deleted = true), emptySet()))
        assertFalse(selected.accepts(live.copy(aggregateId = 18), emptySet()))
        assertFalse(selected.accepts(live.copy(accountName = "SIM"), emptySet()))
        assertFalse(selected.accepts(live.copy(version = -1), emptySet()))
        assertFalse(selected.accepts(live, setOf("Phone:local")))
        assertFalse(selected.copy(rawId = 0).accepts(live, emptySet()))
        assertFalse(selected.copy(aggregateId = 0).accepts(live, emptySet()))
        assertFalse(selected.acceptsData(true, listOf("5550101", "5550999")))
        assertFalse(selected.acceptsData(true, listOf("5550101", "5550102", "5550102")))
    }

    @Test fun accountlessRawRowDoesNotUseTheMediaTekPhoneAccountAlias() {
        val accountless = selected.copy(accountName = "")
        val row = live.copy(accountName = "", accountType = "")
        assertTrue(accountless.accepts(row, emptySet()))
        assertFalse(accountless.accepts(row, setOf(":")))
        assertFalse(accountless.accepts(live, emptySet()))
    }

    @Test fun caseVariantLegitimateRawRowsStayDistinctButExactDuplicateIdentityIsPresentedOnce() {
        val upper = PublicContactCandidate(selected, "Twin Fixture", "structured")
        val otherOwner = selected.copy(rawId = 43, aggregateId = 19, phones = listOf("5550103"))
        val lower = PublicContactCandidate(otherOwner, "twin fixture", "organization")
        val proof = mapOf(42L to live, 43L to live.copy(rawId = 43, aggregateId = 19))
        assertEquals(listOf("structured", "organization"),
            verifiedPublicCandidates(listOf(upper, upper, lower), proof, emptySet()))
        // A genuine second raw contact with the same case-insensitive name and
        // even the same phone number must still retain its own row identity.
        assertEquals(listOf("structured", "organization"),
            verifiedPublicCandidates(listOf(upper, lower.copy(owner = otherOwner.copy(phones = selected.phones))),
                proof, emptySet()))
        assertEquals(emptyList<String>(), verifiedPublicCandidates(
            listOf(upper, upper.copy(displayName = "Conflicting same raw identity")), proof, emptySet()))
    }

    @Test fun freshProofDetectsGhostAfterMissedProviderNotificationAndChangedRevision() {
        val cached = listOf(
            PublicContactCandidate(selected, "Twin Fixture", "live"),
            PublicContactCandidate(selected.copy(rawId = 43), "twin fixture", "ghost"))
        val old = mapOf(42L to live, 43L to live.copy(rawId = 43))
        val afterDelete = mapOf(42L to live)
        val afterReassign = mapOf(42L to live, 43L to live.copy(rawId = 43, aggregateId = 18))
        val afterEdit = old + (42L to live.copy(version = 4))
        assertEquals(listOf("live", "ghost"), verifiedPublicCandidates(cached, old, emptySet()))
        assertNotEquals(old, afterDelete)
        assertNotEquals(old, afterReassign)
        assertNotEquals(old, afterEdit)
        assertNotEquals(old, old + (42L to live.copy(dataSet = "changed-set")))
        assertEquals(listOf("live"), verifiedPublicCandidates(cached, afterDelete, emptySet()))
        assertEquals(listOf("live"), verifiedPublicCandidates(cached, afterReassign, emptySet()))
    }

    @Test fun retainedPublicRosterRequiresExactSourceAndCompleteRawVersions() {
        val roster = PublicContactRoster(setOf("Phone:local"), mapOf(42L to live))
        assertEquals(roster, roster.copy(rows = mapOf(42L to live.copy())))
        assertNotEquals(roster, roster.copy(sources = emptySet()))
        assertNotEquals(roster, roster.copy(rows = emptyMap()))
        assertNotEquals(roster, roster.copy(rows = roster.rows + (43L to live.copy(rawId = 43))))
        assertNotEquals(roster, roster.copy(rows = mapOf(42L to live.copy(version = 4))))
        assertNotEquals(roster, roster.copy(rows = mapOf(42L to live.copy(aggregateId = 18))))
        assertNotEquals(roster, roster.copy(rows = mapOf(42L to live.copy(accountType = "changed"))))
        assertNotEquals(roster, roster.copy(rows = mapOf(42L to live.copy(dataSet = "changed"))))
        val data = PublicSearchDataRevision(42L, "name", 3L, "digest-a")
        val exactData = roster.copy(searchData = mapOf(100L to data))
        assertNotEquals(exactData, exactData.copy(searchData = mapOf(100L to data.copy(version = 4))))
        // Even if a device leaves the raw row and Data version unchanged, a
        // different name/number digest must invalidate the retained lookup.
        assertNotEquals(exactData, exactData.copy(searchData = mapOf(100L to data.copy(digest = "digest-b"))))
        assertNotEquals(exactData, exactData.copy(searchData = emptyMap()))
        val removed = live.copy(rawId = 43, deleted = true)
        assertTrue(roster.matchesIndexedRows(mapOf(42L to live, 43L to removed), emptySet()))
        assertFalse(roster.matchesIndexedRows(mapOf(42L to live, 43L to removed.copy(deleted = false)), emptySet()))
        assertFalse(roster.matchesIndexedRows(mapOf(42L to live.copy(deleted = true)), emptySet()))
    }

    @Test fun installedPublicVariantsKeepExistingReleaseFirstChooserAndDefault() {
        val release = "com.shomer.contacts"
        val debug = "com.shomer.contacts.debug"
        assertEquals(release, preferredPublicContactsPackage { it in setOf(release, debug) })
        assertEquals(debug, preferredPublicContactsPackage { it == debug })
        assertEquals(release, preferredPublicContactsPackage { it == release })
        assertNull(preferredPublicContactsPackage { false })
    }
}
