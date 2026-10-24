"""Read a Spark plan for a join and an aggregate with the PySpark DataFrame API.

NOT EXECUTED by the author of this study: PySpark was not installed where it was written, so the
plan shapes described in the lesson come from the Spark documentation, not from a run of this file.
Run it yourself with a PySpark installation and compare your own explain() output.
"""

from pyspark.sql import SparkSession
from pyspark.sql import functions as F

spark = SparkSession.builder.appName("domain-spark-explain").getOrCreate()

orders = spark.createDataFrame(
    [(1, "c1", 30.0, "2026-01-01"), (2, "c2", 12.5, "2026-01-01"), (3, "c1", 8.0, "2026-01-02")],
    ["order_id", "customer_id", "amount", "order_date"],
)
customers = spark.createDataFrame(
    [("c1", "eu"), ("c2", "us")],
    ["customer_id", "region"],
)

# Transformations only build a logical plan; no job has run yet.
revenue = (
    orders.filter(F.col("order_date") >= "2026-01-01")
    .join(customers, "customer_id")
    .groupBy("region")
    .agg(F.sum("amount").alias("revenue"), F.count("*").alias("orders"))
)

# explain() prints the plans without running the query. Look for the join strategy
# (broadcast versus shuffle) and for Exchange nodes: hash-partitioning exchanges are shuffles,
# while a broadcast exchange is not a shuffle of the large side.
revenue.explain("formatted")

# An action runs jobs (more than one is possible). Shuffle exchanges split stages.
revenue.show()

# To compare join strategies on your own data, hint one side explicitly and read the plan again.
orders.join(F.broadcast(customers), "customer_id").explain("formatted")

spark.stop()
