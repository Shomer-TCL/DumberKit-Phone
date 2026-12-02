package com.shomer.phone.models

sealed class Events {
    data object RefreshCallLog : Events()
}
