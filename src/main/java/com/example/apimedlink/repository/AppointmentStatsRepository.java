package com.example.apimedlink.repository;

import com.example.apimedlink.model.Appointment;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

/** Aggregated appointment statistics. Patient identifiers stay in PostgreSQL. */
public interface AppointmentStatsRepository extends Repository<Appointment, UUID> {

    interface GroupCount {
        String getIndicator();

        String getGroupName();

        long getAppointmentCount();

        long getPatientCount();
    }

    @Transactional(readOnly = true)
    @Query(value = """
            SELECT grouping.indicator AS "indicator", grouping.group_name AS "groupName",
                   count(*) AS "appointmentCount", count(DISTINCT a.patient_id) AS "patientCount"
            FROM appointments a
            JOIN slots s ON s.id = a.slot_id
            JOIN practitioners pr ON pr.id = s.practitioner_id
            JOIN specialties sp ON sp.id = pr.specialty_id
            CROSS JOIN LATERAL (VALUES
                ('APPOINTMENTS_PER_DAY', to_char(s.starts_at AT TIME ZONE 'UTC', 'YYYY-MM-DD')),
                ('APPOINTMENTS_PER_STATUS', a.status),
                ('APPOINTMENTS_PER_SPECIALTY', sp.name)
            ) AS grouping(indicator, group_name)
            WHERE s.starts_at >= :from AND s.starts_at < :to AND grouping.indicator IN (:indicators)
            GROUP BY grouping.indicator, grouping.group_name
            """, nativeQuery = true)
    List<GroupCount> countGroups(@Param("from") Instant from, @Param("to") Instant to,
            @Param("indicators") List<String> indicators);
}
