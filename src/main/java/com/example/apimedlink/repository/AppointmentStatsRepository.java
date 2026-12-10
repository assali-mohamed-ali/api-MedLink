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
        String getGroupName();

        long getAppointmentCount();

        long getPatientCount();
    }

    @Transactional(readOnly = true)
    @Query(value = """
            WITH grouped_appointments AS (
                SELECT CASE :indicator
                    WHEN 'APPOINTMENTS_PER_DAY' THEN to_char(s.starts_at AT TIME ZONE 'UTC', 'YYYY-MM-DD')
                    WHEN 'APPOINTMENTS_PER_STATUS' THEN a.status
                    WHEN 'APPOINTMENTS_PER_SPECIALTY' THEN sp.name
                END AS group_name, a.patient_id
                FROM appointments a
                JOIN slots s ON s.id = a.slot_id
                JOIN practitioners pr ON pr.id = s.practitioner_id
                JOIN specialties sp ON sp.id = pr.specialty_id
                WHERE s.starts_at >= :from AND s.starts_at < :to
            )
            SELECT group_name AS "groupName", count(*) AS "appointmentCount",
                   count(DISTINCT patient_id) AS "patientCount"
            FROM grouped_appointments
            GROUP BY group_name
            """, nativeQuery = true)
    List<GroupCount> countGroups(@Param("from") Instant from, @Param("to") Instant to,
            @Param("indicator") String indicator);
}
