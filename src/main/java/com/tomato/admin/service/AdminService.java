package com.tomato.admin.service;

import com.tomato.common.exception.BadRequestException;
import com.tomato.common.exception.ResourceNotFoundException;
import com.tomato.common.exception.ServiceUnavailableException;
import com.tomato.rider.enums.RiderAvailabilityStatus;
import com.tomato.rider.repository.RiderRepository;
import com.tomato.rider.service.RiderLocationStore;
import com.tomato.user.dto.UserResponse;
import com.tomato.user.entity.User;
import com.tomato.user.enums.Role;
import com.tomato.user.repository.UserRepository;
import java.util.List;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class AdminService {

    private static final Logger log = LoggerFactory.getLogger(AdminService.class);

    private final UserRepository userRepository;
    private final RiderRepository riderRepository;
    private final RiderLocationStore riderLocationStore;

    public AdminService(
            UserRepository userRepository,
            RiderRepository riderRepository,
            RiderLocationStore riderLocationStore
    ) {
        this.userRepository = userRepository;
        this.riderRepository = riderRepository;
        this.riderLocationStore = riderLocationStore;
    }

    @Transactional(readOnly = true)
    public List<UserResponse> listUsers() {
        return userRepository.findAll(Sort.by(Sort.Direction.DESC, "createdAt"))
                .stream()
                .map(UserResponse::from)
                .toList();
    }

    @Transactional
    public UserResponse updateUserActiveStatus(UUID adminUserId, UUID targetUserId, boolean active) {
        if (adminUserId.equals(targetUserId) && !active) {
            throw new BadRequestException("Admin cannot deactivate their own account");
        }
        User target = userRepository.findById(targetUserId)
                .orElseThrow(() -> new ResourceNotFoundException("User not found"));
        target.setActive(active);
        User saved = userRepository.save(target);

        if (saved.getRole() == Role.RIDER) {
            riderRepository.findByUserId(saved.getId()).ifPresent(rider -> {
                rider.setActive(active);
                if (!active) {
                    rider.setAvailabilityStatus(RiderAvailabilityStatus.OFFLINE);
                }
                riderRepository.save(rider);
                if (!active) {
                    evictFromLocationStoreBestEffort(rider.getId());
                }
            });
        }
        return UserResponse.from(saved);
    }

    private void evictFromLocationStoreBestEffort(UUID riderId) {
        try {
            riderLocationStore.markOfflineAndEvict(riderId);
        } catch (ServiceUnavailableException ex) {
            log.warn("Could not evict deactivated riderId={} from live location store: {}", riderId, ex.getMessage());
        }
    }
}
