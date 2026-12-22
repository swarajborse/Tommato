package com.tomato.rider.service;

import com.tomato.common.exception.ResourceNotFoundException;
import com.tomato.rider.dto.RiderProfileResponse;
import com.tomato.rider.dto.UpdateRiderCapacityRequest;
import com.tomato.rider.entity.Rider;
import com.tomato.rider.repository.RiderRepository;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class RiderService {

    private final RiderRepository riderRepository;

    public RiderService(RiderRepository riderRepository) {
        this.riderRepository = riderRepository;
    }

    @Transactional(readOnly = true)
    public RiderProfileResponse getProfileByUserId(UUID userId) {
        Rider rider = findByUserIdOrThrow(userId);
        return RiderProfileResponse.from(rider);
    }

    @Transactional
    public RiderProfileResponse updateCapacity(UUID userId, UpdateRiderCapacityRequest request) {
        Rider rider = findByUserIdOrThrow(userId);
        rider.setCapacity(request.capacity());
        return RiderProfileResponse.from(riderRepository.save(rider));
    }

    private Rider findByUserIdOrThrow(UUID userId) {
        return riderRepository.findByUserId(userId)
                .orElseThrow(() -> new ResourceNotFoundException("Rider profile not found"));
    }
}
