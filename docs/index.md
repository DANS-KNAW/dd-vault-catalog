dd-vault-catalog
================

Catalog of the contents of the DANS Data Vault

Purpose
-------
This service provides a catalog of the contents of the DANS Data Vault. All datasets stored in all [Data Vault Storage Root]{:target=_blank}s is represented by
a metadata record in the catalog. A catalog summary can be retrieved for each dataset. 

Interfaces
----------

### Provided interfaces

#### API

* _Protocol type_: HTTP
* _Internal or external_: **internal**
* _Purpose_: to add, retrieve and delete datasets and dataset versions.

#### Web UI
* _Protocol type_: HTTP
* _Internal or external_: **external**
* _Purpose_: to serve catalog summary pages for datasets.

#### Admin console

* _Protocol type_: HTTP
* _Internal or external_: **internal**
* _Purpose_: to monitor and manage the catalog service.

Deleting records
----------------

Datasets and version exports can be deleted through the API, for example when a dataset is removed from the Data Vault. Deleting is disabled by default;
set `deletionEnabled` to `true` in the configuration to enable it. If it is disabled, a delete request is refused with `403 Forbidden`.

Before deleting any records, the service writes an SQL script that restores them to the directory configured in `restoreScriptsDirectory`, and returns the
path of the script in the response. If the script cannot be written, nothing is deleted.

To undo a deletion, run the script against the database of the service, as the database user of the service, for example:

```bash
psql -h localhost -U <service-db-user> -d <service-db> -f <script>
```

Use the database user of the service, because the metadata of a version export is stored as a PostgreSQL large object, which is owned by the user that
runs the script; by default, PostgreSQL does not allow other users to read it. The script runs in a single transaction; it fails without changes if any of
the records it restores exists again in the meantime.

[Data Vault Storage Root]: {{ data_vault_storage_root_url }}