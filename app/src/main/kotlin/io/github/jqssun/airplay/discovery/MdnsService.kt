package io.github.jqssun.airplay.discovery

data class MdnsService(val name: String, val type: String, val port: Int, val txt: Map<String, String>)
