package dev.karine.booking;

import java.time.Instant;
import java.util.UUID;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

public final class Models {
    private Models() {}

    public record CreateReservation(
            @NotBlank @Pattern(regexp = "[a-z0-9-]{1,64}") String resourceId,
            @NotNull @Min(1) @Max(100) Integer units,
            @NotBlank @Size(max = 64) String guestReference) {}

    public enum Status { ACTIVE, CANCELLED }

    public record Reservation(UUID id, String resourceId, int units,
                              String guestReference, Status status,
                              Instant createdAt, Instant cancelledAt) {}

    public record Inventory(String resourceId, int capacity, int reserved, int available) {}

    public record CreateResult(Reservation reservation, boolean replayed) {}
}
