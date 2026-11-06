#!/usr/bin/env python3
"""통합 개발 클러스터의 시작·상태·예제 주문·종료. 운영 서버에는 사용하지 않습니다."""
import argparse
import json
import re
from pathlib import Path
from topology import Cluster, ROOT, command
from verify import order


def load(path):
    path=Path(path).resolve()
    runtime=(ROOT/'dev/runtime').resolve()
    if runtime not in path.parents:
        raise ValueError('dev/runtime 아래의 클러스터 파일만 사용합니다.')
    data=json.loads(path.read_text())
    if not re.fullmatch(r'titan-ha-integrated-[0-9a-f]{10}',data['id']):
        raise ValueError('통합 실습의 실행 ID가 아닙니다.')
    if Path(data['directory']).resolve()!=path.parent:
        raise ValueError('실행 디렉터리가 일치하지 않습니다.')
    cluster=Cluster.__new__(Cluster)
    for key in ('id','names','client','apps','routers','primary','standby','brokers','sentinels','redis_nodes','vip','url'):
        setattr(cluster,key,data[key])
    cluster.directory=path.parent
    # 모든 노드의 소유 표시를 먼저 확인하고, 그 뒤에만 변경을 허용합니다.
    for name in cluster.names:
        record=json.loads(command('docker','inspect',name))[0]
        if record['Config']['Labels'].get('titan.ha.lab')!=cluster.id:
            raise ValueError('다른 실행의 노드는 조작할 수 없습니다.')
    return cluster


def main():
    parser=argparse.ArgumentParser()
    parser.add_argument('action',choices=('up','status','markets','order','down'))
    parser.add_argument('manifest',nargs='?')
    parser.add_argument('--request-id')
    parser.add_argument('--side',choices=('BUY','SELL'),default='BUY')
    args=parser.parse_args()
    if args.action=='up':
        with Cluster(keep=True) as cluster:
            cluster.setup()
        return
    if not args.manifest: parser.error('시작할 때 출력된 cluster.json 경로가 필요합니다.')
    cluster=load(args.manifest)
    if args.action=='status':
        for name in cluster.names:
            print(command('docker','inspect','--format','{{.Name}} {{.State.Status}}',name))
        print('같은 접속 주소: '+cluster.url)
    elif args.action=='markets':
        print(cluster.curl(cluster.url+'/v1/markets'))
    elif args.action=='order':
        if not args.request_id: parser.error('--request-id를 지정하세요. 재시도할 때 같은 값을 사용합니다.')
        print(json.dumps(order(cluster,args.request_id,args.side),indent=2))
    elif args.action=='down':
        for name in list(reversed(cluster.names)):
            cluster.fence(name)
        command('docker','network','rm',cluster.id)
        print('이 실행의 컨테이너와 네트워크만 종료했습니다. 결과·키 파일은 runtime에 남아 있습니다.')


if __name__=='__main__':
    main()
