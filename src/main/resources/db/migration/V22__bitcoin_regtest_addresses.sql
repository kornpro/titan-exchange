-- 운영 BTC와 구분되는 regtest 전용 자산입니다. 네트워크는 명시적으로 켜기 전까지 비활성입니다.
INSERT INTO exchange.assets(code,decimal_places,enabled) VALUES ('RBTC',8,TRUE);
INSERT INTO exchange.transfer_networks(code,enabled) VALUES ('BITCOIN_REGTEST',FALSE);
