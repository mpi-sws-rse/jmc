This directory holds code of [Apache Spark](https://github.com/apache/spark), under the Apache License 2.0; `NOTICE` is the part of Spark's notice that applies to it. It is not part of JMC and is in no published artifact.

`BlockInfoManager.scala` is `core/src/main/scala/org/apache/spark/storage/BlockInfoManager.scala` of commit 5d4e105709ef41199da97c05136dfd7c4579b419, which is later than the release 4.3.0, with one change in `acquireLock`: when it has the lock, it checks that the block is still registered.
