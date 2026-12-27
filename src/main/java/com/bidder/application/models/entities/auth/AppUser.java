/* (C) 2026
bidder.app */
package com.bidder.application.models.entities.auth;

import com.bidder.application.models.entities.BaseEntity;
import com.bidder.application.models.entities.catalog.PickupLocation;
import jakarta.annotation.Nullable;
import jakarta.persistence.*;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import java.util.Collection;
import java.util.List;
import java.util.UUID;
import lombok.*;
import models.ContactType;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.userdetails.UserDetails;

@Setter
@Getter
@Builder
@AllArgsConstructor
@NoArgsConstructor
@Entity
@Table(schema = "identity_and_auth_service", name = "app_user")
@EqualsAndHashCode(callSuper = true)
public class AppUser extends BaseEntity implements UserDetails {

  @Id
  @GeneratedValue(strategy = GenerationType.UUID)
  private UUID id;

  @NotNull private String fullName;

  @NotNull private String password;

  private String email;

  // ToDo: to be broken down
  private String phoneNumber;

  @JdbcTypeCode(SqlTypes.JSON)
  @Column(name = "verification_data")
  private AccountVerification verificationData;

  @Nullable
  @Enumerated(EnumType.STRING)
  private ContactType preferredContactMethod;

  @Enumerated(EnumType.STRING)
  @Builder.Default
  private UserRole role = UserRole.USER;

  @Valid
  @JdbcTypeCode(SqlTypes.JSON)
  @Column(name = "pickup_location", columnDefinition = "jsonb")
  private PickupLocation deliveryAddress;

  public AppUser(UUID id, String email, String phoneNumber, String password) {
    this.id = id;
    this.email = email;
    this.phoneNumber = phoneNumber;
    this.password = password;
  }

  public AppUser(UUID id, UserDetails userDetails) {
    this.id = id;
    this.email = userDetails.getUsername();
    this.password = userDetails.getPassword();
  }

  public String getFirstName() {
    var spaceIndex = this.fullName.indexOf(' ');

    if (spaceIndex > 0) {
      return this.fullName.substring(0, spaceIndex);
    }

    return "";
  }

  @Override
  public Collection<? extends GrantedAuthority> getAuthorities() {
    var r = role != null ? role : UserRole.USER;
    return List.of(new SimpleGrantedAuthority("ROLE_" + r.name()));
  }

  @Override
  public String getUsername() {
    return email != null ? email : phoneNumber;
  }

  @Override
  public boolean isEnabled() {
    var data = getVerificationData();
    if (data == null) {
      return false;
    }

    return data.isVerified();
  }
}
