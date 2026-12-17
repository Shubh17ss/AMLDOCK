package nz.amldock.pep;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.concurrent.atomic.AtomicReference;

import static nz.amldock.pep.PepFixtures.settings;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class PepReferenceDataTest {

    @Mock OpenSanctionsClient client;
    final ObjectMapper json = new ObjectMapper();
    final AtomicReference<Instant> now = new AtomicReference<>(Instant.parse("2026-12-17T00:00:00Z"));

    PepReferenceData reference(boolean enabled) {
        Clock clock = new Clock() {
            @Override public java.time.ZoneId getZone() { return ZoneOffset.UTC; }
            @Override public Clock withZone(java.time.ZoneId zone) { return this; }
            @Override public Instant instant() { return now.get(); }
        };
        return new PepReferenceData(client, settings(enabled), clock);
    }

    @Test
    void datasetsAreTitledFromTheCatalog() throws Exception {
        when(client.catalog()).thenReturn(json.readTree("""
                {"datasets":[{"name":"nz_parliament","title":"NZ Parliament","summary":"Members",
                  "publisher":{"name":"Parliament","name_en":"New Zealand Parliament"},"url":"https://p.example"}]}
                """));
        PepReferenceData ref = reference(true);

        var d = ref.dataset("nz_parliament");
        assertThat(d.title()).isEqualTo("NZ Parliament");
        assertThat(d.publisher()).isEqualTo("New Zealand Parliament");
        assertThat(ref.dataset("unknown").title()).isNull();
        assertThat(ref.titlesOf(java.util.List.of("nz_parliament", "unknown"))).containsExactly("NZ Parliament", "unknown");
    }

    @Test
    void theCatalogIsFetchedAtMostOnceADay() throws Exception {
        when(client.catalog()).thenReturn(json.readTree("{\"datasets\":[]}"));
        PepReferenceData ref = reference(true);

        ref.datasets();
        now.set(now.get().plus(Duration.ofHours(23)));
        ref.datasets();
        verify(client, times(1)).catalog();

        now.set(now.get().plus(Duration.ofHours(2)));
        ref.datasets();
        verify(client, times(2)).catalog();
    }

    @Test
    void aFailedFetchFallsBackToCodesAndWaitsBeforeRetrying() {
        when(client.catalog()).thenThrow(new OpenSanctionsException("HTTP 503", true, null));
        PepReferenceData ref = reference(true);

        assertThat(ref.dataset("nz_parliament").title()).isNull();
        ref.datasets();
        verify(client, times(1)).catalog();

        now.set(now.get().plus(Duration.ofMinutes(16)));
        ref.datasets();
        verify(client, times(2)).catalog();
    }

    @Test
    void nothingIsFetchedWhileScreeningIsOff() {
        reference(false).datasets();
        verify(client, never()).catalog();
    }
}
