package me.dhlee.timedeal.product

import org.springframework.data.repository.CrudRepository

interface ProductRepository : CrudRepository<Product, Long>
