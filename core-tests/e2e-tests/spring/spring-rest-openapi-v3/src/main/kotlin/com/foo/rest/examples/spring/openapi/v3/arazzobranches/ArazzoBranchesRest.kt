package com.foo.rest.examples.spring.openapi.v3.arazzobranches

import com.foo.rest.examples.spring.openapi.v3.arazzo.CouponDto
import com.foo.rest.examples.spring.openapi.v3.arazzo.OrderDto
import com.foo.rest.examples.spring.openapi.v3.arazzo.PetDto
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController

@RestController
open class ArazzoBranchesRest {

    /**
     * Flags track which workflow steps have been executed, simulating Arazzo-style step dependencies.
     * [resetState] resets them before each test individual so evaluations do not share state.
     */
    companion object {
        private var executeFindPetsByTags: Boolean = false
        private var executeFindPetsByStatus: Boolean = false
        private var executeGetPetCoupons: Boolean = false

        @JvmStatic
        fun resetState() {
            executeFindPetsByTags = false
            executeFindPetsByStatus = false
            executeGetPetCoupons = false
        }
    }

    private fun samplePet(): PetDto = PetDto(
        id = 1,
        name = "doggie",
        photoUrls = listOf("http://example.com/photo"),
        price = 9.99,
    )

    @GetMapping("/pet/findByTags")
    open fun findPetsByTags(
        @RequestParam(required = false) tags: List<String>?,
    ): ResponseEntity<List<PetDto>> {
        executeFindPetsByTags = true
        return ResponseEntity.ok(listOf(samplePet()))
    }

    @GetMapping("/pet/findByStatus")
    open fun findPetsByStatus(
        @RequestParam(required = false) status: String?,
        @RequestParam page: Int,
        @RequestParam(required = false, defaultValue = "10") pageSize: Int?,
    ): ResponseEntity<List<PetDto>> {
        executeFindPetsByStatus = true
        return ResponseEntity.ok(listOf(samplePet()))
    }

    @GetMapping("/pet/{petId}/coupons")
    open fun getPetCoupons(@PathVariable petId: Long): ResponseEntity<CouponDto> {
        if (executeFindPetsByTags) {
            executeGetPetCoupons = true
            return ResponseEntity.ok(CouponDto(couponCode = "SUMMERSALE"))
        }

        return ResponseEntity.status(HttpStatus.BAD_REQUEST).build()
    }

    @PostMapping(path = ["/store/order"], consumes = [MediaType.APPLICATION_JSON_VALUE])
    open fun placeOrder(@RequestBody order: OrderDto): ResponseEntity<OrderDto> {
        // own target for findByTags -> findByStatus -> placeOrder, else the shorter findByStatus -> placeOrder replaces it in the archive
        if (executeFindPetsByTags && executeFindPetsByStatus) {
            return ResponseEntity.ok(order.copy(id = 2))
        }

        // Arazzo branches may reach placeOrder after findByTags only (goto / skip coupons).
        if (executeGetPetCoupons || executeFindPetsByStatus || executeFindPetsByTags) {
            return ResponseEntity.ok(order.copy(id = 1))
        }

        return ResponseEntity.status(HttpStatus.BAD_REQUEST).build()
    }
}
