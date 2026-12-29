    #[derive(Default)]
    struct ControlCapture(Mutex<Vec<Vec<u8>>>);
    impl ClinkStream for ControlCapture {
        fn read(&self, _: &mut [u8]) -> std::io::Result<usize> { Ok(0) }
        fn write_all(&self, bytes: &[u8]) -> std::io::Result<()> {
            self.0.lock().unwrap().push(bytes.to_vec());
            Ok(())
        }
        fn set_read_timeout(&self, _: Option<Duration>) -> std::io::Result<()> { Ok(()) }
        fn shutdown(&self) -> std::io::Result<()> { Ok(()) }
    }

    #[test]
    fn a07_empty_app_list_and_stop_use_real_dispatch_and_encrypted_replies() {
        let session = session(Arc::new(Callbacks::default()));
        let key = [19; 16]; // 合成的本轮测试密钥，不涉及设备身份。
        let ports = session.options.ports;
        let capture = Arc::new(ControlCapture::default());
        let mut owner = owner(&session, key);
        owner.sockets.insert(ports.control, capture.clone());
        let wfd = WfdSource::new("127.0.0.1".into(), ports);
        let mut frame = incoming(&key, 147, 1, 26, 1, 1, &[]);
        frame.body.clear(); // 复现 A07 日志中的 20 字节、无负载请求。
        owner.handle(ports.control, &frame, &wfd, &origin()).unwrap();
        let response = Frame::decode(&capture.0.lock().unwrap()[0]).unwrap();
        assert_eq!((response.source, response.format, response.category, response.method, response.kind, response.sequence), (1, 1, 1, 27, 2, 147));
        let decrypted = SecureRecord::new(&key).unwrap().open(&response.body).unwrap();
        let list = Fields::decode(&decrypted).unwrap();
        assert_eq!(list.number(1).unwrap(), 1);
        assert_eq!(Fields::decode(list.bytes(2).unwrap()).unwrap().number(1).unwrap(), 1001);
        assert!(!session.shared.stop_requested.load(Ordering::Acquire));
        frame.method = 23;
        frame.kind = 3;
        frame.sequence = 215;
        owner.handle(ports.control, &frame, &wfd, &origin()).unwrap();
        let ack = Frame::decode(&capture.0.lock().unwrap()[1]).unwrap();
        assert_eq!((ack.category, ack.kind, ack.sequence, ack.format), (7, 2, 215, 0));
        assert!(SecureRecord::new(&key).unwrap().open(&ack.body).unwrap().is_empty());
        assert!(session.shared.stop_requested.load(Ordering::Acquire));
    }

    #[test]
    fn a07_app_detail_invoke_pause_resume_and_ack_use_encrypted_control() {
        let session = session(Arc::new(Callbacks::default()));
        let key = [29; 16];
        let ports = session.options.ports;
        let capture = Arc::new(ControlCapture::default());
        let mut owner = owner(&session, key);
        owner.sockets.insert(ports.control, capture.clone());
        let wfd = WfdSource::new("127.0.0.1".into(), ports);
        owner.handle(ports.control, &incoming(&key, 200, 1, 28, 1, 1, &[8,1,18,2,0xe9,7]), &wfd, &origin()).unwrap();
        let decode = |index: usize| {
            let frame = Frame::decode(&capture.0.lock().unwrap()[index]).unwrap();
            let body = SecureRecord::new(&key).unwrap().open(&frame.body).unwrap();
            (frame, Fields::decode(&body).unwrap())
        };
        let (response, fields) = decode(0);
        assert_eq!((response.method, response.kind, response.sequence), (29,2,200));
        let app = Fields::decode(fields.bytes(2).unwrap()).unwrap();
        assert!(app.bytes(5).unwrap().starts_with(b"\x89PNG"));
        // START 的字段 3 可按 proto3 默认省略；displayMode=3 必须原样同步。
        owner.handle(ports.control, &incoming(&key,201,1,30,3,1,&[8,0xe9,7,32,3]), &wfd,&origin()).unwrap();
        let (state, fields) = decode(1);
        assert_eq!((state.method,state.kind),(31,3));
        assert_eq!((fields.number(1).unwrap(),fields.number(3).unwrap(),fields.number(4).unwrap()),(1001,3,0));
        let (ack, _) = decode(2);
        assert_eq!((ack.category,ack.kind,ack.sequence),(7,2,201));
        owner.handle(ports.control, &incoming(&key,202,1,5,0,1,&[]), &wfd,&origin()).unwrap();
        assert_eq!(decode(3).1.number(4).unwrap(),2);
        owner.handle(ports.control, &incoming(&key,203,1,4,0,1,&[]), &wfd,&origin()).unwrap();
        assert_eq!(decode(4).1.number(4).unwrap(),3);
        // 未携带编号的详情请求表示查询全部，允许与列表请求一样的空记录形式。
        let mut all = incoming(&key,204,1,28,1,1,&[]);
        all.body.clear();
        owner.handle(ports.control,&all,&wfd,&origin()).unwrap();
        assert_eq!(decode(5).0.method,29);
        assert!(!session.shared.stop_requested.load(Ordering::Acquire));
    }

    #[test]
    fn a07_empty_exception_does_not_accept_other_lanes_or_bad_gcm() {
        let key = [23; 16];
        for case in 0..7 {
            let session = session(Arc::new(Callbacks::default()));
            let ports = session.options.ports;
            let capture = Arc::new(ControlCapture::default());
            let mut owner = owner(&session, key);
            owner.sockets.insert(ports.control, capture.clone());
            let wfd = WfdSource::new("127.0.0.1".into(), ports);
            let mut frame = incoming(&key, 147, 1, 26, 1, 1, &[]);
            frame.body.clear();
            let mut service = ports.control;
            match case {
                0 => owner.certified = false,
                1 => service = ports.media,
                2 => frame.category = 2,
                3 => frame.format = 0,
                4 => frame.kind = 2,
                5 => frame.body = vec![0],
                _ => {
                    frame.body = SecureRecord::new(&key).unwrap().seal(&[]).unwrap();
                    *frame.body.last_mut().unwrap() ^= 1;
                }
            }
            owner.handle(service, &frame, &wfd, &origin()).unwrap();
            assert!(capture.0.lock().unwrap().is_empty(), "case {case}");
            assert!(!session.shared.stop_requested.load(Ordering::Acquire));
            assert_eq!(owner.malformed_records.len(), 1);
        }
    }
