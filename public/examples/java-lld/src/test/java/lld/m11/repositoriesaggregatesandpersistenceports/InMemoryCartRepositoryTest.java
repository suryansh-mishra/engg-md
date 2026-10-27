package lld.m11.repositoriesaggregatesandpersistenceports;

class InMemoryCartRepositoryTest extends CartRepositoryContract {

    @Override
    CartRepository newRepository() {
        return new InMemoryCartRepository();
    }
}
