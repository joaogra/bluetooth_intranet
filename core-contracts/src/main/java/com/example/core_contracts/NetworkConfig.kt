package com.example.core_contracts

enum class NodeRole {
    GATEWAY, // Celular com internet
    CLIENT // Celular offline conectado ao Gateway
}

object NetworkConstants {
    const val SUBNET_PREFIX = "10.0.0."
    const val GATEWAY_VIRTUAL_IP = "10.0.0.1"
    const val VIRTUAL_MTU = 512
}