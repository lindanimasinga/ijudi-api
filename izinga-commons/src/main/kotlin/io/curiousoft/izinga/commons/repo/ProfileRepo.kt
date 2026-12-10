package io.curiousoft.izinga.commons.repo

import io.curiousoft.izinga.commons.model.Profile
import io.curiousoft.izinga.commons.model.ProfileRoles
import org.springframework.data.mongodb.repository.MongoRepository
import org.springframework.data.repository.NoRepositoryBean

/**
 * Abstract base repository for all profile types (store, user).
 * @NoRepositoryBean prevents Spring Data from trying to instantiate this generic interface
 * directly — only the concrete subtypes (StoreRepository, UserProfileRepo) should be beans.
 */
@NoRepositoryBean
interface ProfileRepo<U : Profile> : MongoRepository<U, String> {
    fun existsByMobileNumber(id: String): Boolean
    fun findByRole(role: ProfileRoles): List<U>?
}