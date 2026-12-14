package no.noteng.cano

import android.app.Application
import no.noteng.cano.data.CanoDatabase
import no.noteng.cano.data.Repository

class CanoApp : Application() {
    val repository: Repository by lazy { Repository(CanoDatabase.create(this)) }
}
