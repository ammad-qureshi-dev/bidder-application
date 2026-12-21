/* (C) 2026
bidder.app */
package com.bidder.application.repositories.auth;

import com.bidder.application.models.entities.auth.AppUser;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface AppUserRepository extends JpaRepository<AppUser, UUID> {

  @Query(
      """
			    SELECT COUNT(u) > 0
			    FROM AppUser u
			    WHERE LOWER(u.email) = LOWER(:email)
			""")
  boolean emailExists(@Param("email") String email);

  Optional<AppUser> findByEmail(String email);

  Optional<AppUser> findByPhoneNumber(String phoneNumber);

  Optional<AppUser> findByEmailIgnoreCase(String email);

  List<AppUser> findAllByRoleIsNull();

  @Query(
      value =
          """
			select *
			from identity_and_auth_service.app_user a
			where (a.verification_data->>'verified')::boolean = false
			  and a.verification_data->>'status' is not distinct from cast(:status as text)
			  and to_timestamp((a.verification_data->>'lastRemindedOn')::double precision) < now() - (:day * interval '1 day')
			  and to_timestamp((a.verification_data->>'expirationDate')::double precision) > now()
			""",
      nativeQuery = true)
  List<AppUser> findUsersDueForReminder(@Param("status") String status, @Param("day") long day);

  @Query(
      value =
          """
			select *
			from identity_and_auth_service.app_user a
			where (a.verification_data->>'verified')::boolean = false
			  and a.verification_data->>'status' = 'FINAL_REMINDER'
			  and to_timestamp((a.verification_data->>'expirationDate')::double precision) <= now()
			""",
      nativeQuery = true)
  List<AppUser> findUsersPastExpiryDate();
}
